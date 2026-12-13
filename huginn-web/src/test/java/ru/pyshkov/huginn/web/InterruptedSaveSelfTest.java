package ru.pyshkov.huginn.web;

import ru.pyshkov.huginn.agent.InMemoryConversationStore;
import ru.pyshkov.huginn.agent.model.ModelException;
import ru.pyshkov.huginn.agent.model.ModelFailureCode;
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

import static ru.pyshkov.huginn.web.TurnTestSupport.require;

/**
 * Обрыв генерации ошибкой: {@code agent_error} с кодом и признаком повтора,
 * в истории остаются сообщение пользователя и частичный ответ со статусом
 * {@code INTERRUPTED}.
 */
public final class InterruptedSaveSelfTest {

    public static void main(String[] args) throws Exception {
        InMemoryConversationStore store = new InMemoryConversationStore();
        store.create(TurnTestSupport.session("s1"));
        GenerationRegistry registry = new GenerationRegistry();
        TurnTestSupport.FakeModel model = TurnTestSupport.FakeModel.failing(
                new ModelException("Генерация прервана: соединение с моделью потеряно.",
                        ModelFailureCode.STREAM_BROKEN));
        ExecutorService executor = TurnTestSupport.executor();
        ScheduledExecutorService scheduler = TurnTestSupport.scheduler();
        try {
            ChatController controller = TurnTestSupport.controller(store, model, registry,
                    name -> true, executor, scheduler);
            GenerationRegistry.Generation generation = registry.begin("err-1", "s1",
                    "fake");
            TurnTestSupport.RecordingSink sink = new TurnTestSupport.RecordingSink();
            CountDownLatch done = new CountDownLatch(1);
            controller.startTurn("s1", TurnTestSupport.request("Вопрос", "err-1"),
                    generation, sink, new AtomicBoolean(false), done::countDown);
            require(done.await(5, TimeUnit.SECONDS), "ход не завершился");

            List<TurnTestSupport.Sent> errors = sink.named("agent_error");
            require(errors.size() == 1, "agent_error: " + errors.size());
            Map<String, Object> payload = TurnTestSupport.RecordingSink.payload(
                    errors.get(0));
            require("STREAM_BROKEN".equals(payload.get("code")),
                    "код: " + payload.get("code"));
            require(Boolean.TRUE.equals(payload.get("retryable")),
                    "retryable: " + payload.get("retryable"));
            require(String.valueOf(payload.get("message"))
                            .contains("соединение с моделью потеряно"),
                    "текст: " + payload.get("message"));
            require(sink.named("final").isEmpty(), "финал не должен приходить");
            require(sink.named("cancelled").isEmpty(), "ошибка — не отмена");

            AgentSession saved = store.find("s1").orElseThrow();
            require(saved.messages().size() >= 2, "история: " + saved.messages().size());
            AgentMessage user = saved.messages().get(saved.messages().size() - 2);
            require(user.role() == Role.USER && "Вопрос".equals(user.content()),
                    "сообщение пользователя: " + user.role() + " " + user.content());
            AgentMessage assistant = saved.messages().get(saved.messages().size() - 1);
            require(assistant.role() == Role.ASSISTANT, "ответ не ассистент");
            require("ab".equals(assistant.content()),
                    "частичный текст: " + assistant.content());
            require(assistant.status() == MessageStatus.INTERRUPTED,
                    "статус: " + assistant.status());
            require(!registry.busy(), "слот не освободился после ошибки");
        } finally {
            executor.shutdownNow();
            scheduler.shutdownNow();
        }
        System.out.println("InterruptedSaveSelfTest OK");
    }
}
