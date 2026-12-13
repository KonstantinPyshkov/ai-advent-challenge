package ru.pyshkov.huginn.web;

import ru.pyshkov.huginn.agent.InMemoryConversationStore;
import ru.pyshkov.huginn.core.AgentLimits;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.MessageStatus;
import ru.pyshkov.huginn.core.Mode;
import ru.pyshkov.huginn.core.Role;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static ru.pyshkov.huginn.web.TurnTestSupport.require;

/**
 * Запись в закрытый эмиттер: unchecked-исключение (IllegalStateException)
 * означает, что клиент ушёл. Накопленный частичный ответ должен сохраниться
 * со статусом {@code CANCELLED_CLIENT}, а слот — освободиться.
 */
public final class EmitterGoneSelfTest {

    public static void main(String[] args) throws Exception {
        InMemoryConversationStore store = new InMemoryConversationStore();
        store.create(TurnTestSupport.session("e1"));
        store.create(apiSession("e2"));
        store.create(TurnTestSupport.session("e3"));
        GenerationRegistry registry = new GenerationRegistry();
        ExecutorService executor = TurnTestSupport.executor();
        ScheduledExecutorService scheduler = TurnTestSupport.scheduler();
        try {
            // Ошибка до событий: agent_error записать уже нельзя, но частичный
            // ход обязан сохраниться как отмена клиента.
            reportWriteFails(store, registry, executor, scheduler);

            // Обрыв записи на третьей дельте: текст сохраняется.
            deltaWriteFails(store, registry, executor, scheduler);

            // Такт фаз получает unchecked-исключение от эмиттера.
            tickWriteFails(store, registry, executor, scheduler);
        } finally {
            executor.shutdownNow();
            scheduler.shutdownNow();
        }
        System.out.println("EmitterGoneSelfTest OK");
    }

    private static AgentSession apiSession(String id) {
        Instant now = Instant.now();
        return new AgentSession(id, "чужой режим", Mode.API, "fake", "full", List.of(),
                Map.of(), null, 0, AgentLimits.defaults(), now, now);
    }

    private static void reportWriteFails(InMemoryConversationStore store,
                                         GenerationRegistry registry,
                                         ExecutorService executor,
                                         ScheduledExecutorService scheduler) throws Exception {
        TurnTestSupport.FakeModel model = new TurnTestSupport.FakeModel(0, "a");
        ChatController controller = TurnTestSupport.controller(store, model, registry,
                name -> true, executor, scheduler);
        GenerationRegistry.Generation generation = registry.begin("gone-report", "e2",
                "fake");
        TurnTestSupport.RecordingSink sink = new TurnTestSupport.RecordingSink(sent -> {
            if ("agent_error".equals(sent.name())) {
                throw new IllegalStateException("эмиттер уже закрыт");
            }
        });
        CountDownLatch done = new CountDownLatch(1);
        controller.startTurn("e2", TurnTestSupport.request("Вопрос", "gone-report"),
                generation, sink, new AtomicBoolean(false), done::countDown);
        require(done.await(5, TimeUnit.SECONDS), "ход с ошибкой не завершился");
        require(!registry.busy(), "слот не освободился после сбоя записи ошибки");

        AgentSession saved = store.find("e2").orElseThrow();
        AgentMessage assistant = lastAssistant(saved);
        require(assistant.status() == MessageStatus.CANCELLED_CLIENT,
                "статус после сбоя agent_error: " + assistant.status());
        require(saved.messages().stream().anyMatch(message ->
                        message.role() == Role.USER && "Вопрос".equals(message.content())),
                "сообщение пользователя не сохранилось");
    }

    private static void deltaWriteFails(InMemoryConversationStore store,
                                        GenerationRegistry registry,
                                        ExecutorService executor,
                                        ScheduledExecutorService scheduler) throws Exception {
        TurnTestSupport.FakeModel model = new TurnTestSupport.FakeModel(40,
                "a", "b", "c", "d", "e");
        ChatController controller = TurnTestSupport.controller(store, model, registry,
                name -> true, executor, scheduler);
        GenerationRegistry.Generation generation = registry.begin("gone-delta", "e1",
                "fake");
        AtomicInteger deltas = new AtomicInteger();
        TurnTestSupport.RecordingSink sink = new TurnTestSupport.RecordingSink(sent -> {
            if ("model_delta".equals(sent.name()) && deltas.incrementAndGet() == 3) {
                throw new IllegalStateException("страница закрыта");
            }
        });
        CountDownLatch done = new CountDownLatch(1);
        controller.startTurn("e1", TurnTestSupport.request("Вопрос", "gone-delta"),
                generation, sink, new AtomicBoolean(false), done::countDown);
        require(done.await(5, TimeUnit.SECONDS), "ход с обрывом дельты не завершился");
        require(!registry.busy(), "слот не освободился после обрыва дельты");

        java.util.List<TurnTestSupport.Sent> cancelled = sink.named("cancelled");
        require(cancelled.size() == 1, "cancelled: " + cancelled.size());
        Map<String, Object> payload = TurnTestSupport.RecordingSink.payload(
                cancelled.get(0));
        require("client".equals(payload.get("reason")),
                "причина: " + payload.get("reason"));
        require("abc".equals(payload.get("content")),
                "накопленный текст: " + payload.get("content"));
        require(sink.count("model_delta") == 3,
                "новые дельты после отмены: " + sink.count("model_delta"));

        AgentSession saved = store.find("e1").orElseThrow();
        AgentMessage assistant = lastAssistant(saved);
        require(assistant.status() == MessageStatus.CANCELLED_CLIENT,
                "статус: " + assistant.status());
        require("abc".equals(assistant.content()),
                "частичный текст: " + assistant.content());
    }

    private static void tickWriteFails(InMemoryConversationStore store,
                                       GenerationRegistry registry,
                                       ExecutorService executor,
                                       ScheduledExecutorService scheduler) throws Exception {
        TurnTestSupport.FakeModel model = new TurnTestSupport.FakeModel(120,
                "a", "b", "c");
        ChatController controller = TurnTestSupport.controller(store, model, registry,
                name -> true, executor, scheduler);
        controller.phaseTickMs(40);
        GenerationRegistry.Generation generation = registry.begin("gone-tick", "e3",
                "fake");
        TurnTestSupport.RecordingSink sink = new TurnTestSupport.RecordingSink(sent -> {
            if ("phase".equals(sent.name())) {
                throw new IllegalStateException("такт не записался");
            }
        });
        CountDownLatch done = new CountDownLatch(1);
        controller.startTurn("e3", TurnTestSupport.request("Вопрос", "gone-tick"),
                generation, sink, new AtomicBoolean(false), done::countDown);
        require(done.await(5, TimeUnit.SECONDS), "ход с обрывом такта не завершился");
        require("client".equals(generation.cancelReason()),
                "причина отмены: " + generation.cancelReason());
        require(!registry.busy(), "слот не освободился после обрыва такта");

        AgentSession saved = store.find("e3").orElseThrow();
        AgentMessage assistant = lastAssistant(saved);
        require(assistant.status() == MessageStatus.CANCELLED_CLIENT,
                "статус: " + assistant.status());
    }

    private static AgentMessage lastAssistant(AgentSession session) {
        return session.messages().stream()
                .filter(message -> message.role() == Role.ASSISTANT)
                .reduce((first, second) -> second)
                .orElseThrow(() -> new AssertionError("нет ответа ассистента"));
    }
}
