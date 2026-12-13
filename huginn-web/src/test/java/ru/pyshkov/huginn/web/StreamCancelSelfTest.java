package ru.pyshkov.huginn.web;

import ru.pyshkov.huginn.agent.InMemoryConversationStore;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.MessageStatus;
import ru.pyshkov.huginn.core.Role;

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
 * Отмена после третьей дельты: приходит {@code cancelled} с причиной
 * {@code user}, накопленный текст сохраняется со статусом
 * {@code CANCELLED_USER}, новые дельты не принимаются.
 */
public final class StreamCancelSelfTest {

    public static void main(String[] args) throws Exception {
        InMemoryConversationStore store = new InMemoryConversationStore();
        store.create(TurnTestSupport.session("s1"));
        GenerationRegistry registry = new GenerationRegistry();
        TurnTestSupport.FakeModel model = new TurnTestSupport.FakeModel(40,
                "a", "b", "c", "d", "e");
        ExecutorService executor = TurnTestSupport.executor();
        ScheduledExecutorService scheduler = TurnTestSupport.scheduler();
        try {
            ChatController controller = TurnTestSupport.controller(store, model, registry,
                    name -> true, executor, scheduler);
            GenerationRegistry.Generation generation = registry.begin("req-1", "s1",
                    "fake");
            require(generation != null, "слот должен быть свободен");

            AtomicInteger deltas = new AtomicInteger();
            TurnTestSupport.RecordingSink sink = new TurnTestSupport.RecordingSink(sent -> {
                if ("model_delta".equals(sent.name()) && deltas.incrementAndGet() == 3) {
                    registry.cancel("s1", "req-1", "user");
                }
            });
            CountDownLatch done = new CountDownLatch(1);
            controller.startTurn("s1", TurnTestSupport.request("Вопрос", "req-1"),
                    generation, sink, new AtomicBoolean(false), done::countDown);

            require(done.await(5, TimeUnit.SECONDS), "ход не завершился");

            List<TurnTestSupport.Sent> cancelled = sink.named("cancelled");
            require(cancelled.size() == 1, "cancelled: " + cancelled.size());
            Map<String, Object> payload = TurnTestSupport.RecordingSink.payload(
                    cancelled.get(0));
            require("user".equals(payload.get("reason")),
                    "reason: " + payload.get("reason"));
            require("abc".equals(payload.get("content")),
                    "накопленный текст: " + payload.get("content"));
            require(payload.get("durationMs") != null, "durationMs отсутствует");
            require("fake".equals(payload.get("model")), "model: " + payload.get("model"));

            require(sink.count("model_delta") == 3,
                    "после отмены пришли новые дельты: " + sink.count("model_delta"));
            require(sink.count("agent_error") == 0,
                    "отмена не должна превращаться в agent_error");

            AgentSession saved = store.find("s1").orElseThrow();
            AgentMessage user = saved.messages().stream()
                    .filter(message -> message.role() == Role.USER)
                    .reduce((first, second) -> second).orElseThrow();
            require("Вопрос".equals(user.content()), "сообщение пользователя: "
                    + user.content());
            AgentMessage assistant = saved.messages().get(saved.messages().size() - 1);
            require(assistant.role() == Role.ASSISTANT, "последнее сообщение не ассистент");
            require("abc".equals(assistant.content()), "текст ответа: "
                    + assistant.content());
            require(assistant.status() == MessageStatus.CANCELLED_USER,
                    "статус: " + assistant.status());

            require(!registry.busy(), "слот не освободился после отмены");
        } finally {
            executor.shutdownNow();
            scheduler.shutdownNow();
        }
        System.out.println("StreamCancelSelfTest OK");
    }
}
