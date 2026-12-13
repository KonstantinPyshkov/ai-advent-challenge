package ru.pyshkov.huginn.web;

import ru.pyshkov.huginn.agent.InMemoryConversationStore;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;

import static ru.pyshkov.huginn.web.TurnTestSupport.require;

/**
 * Второй запрос во время активного хода получает поток с одним событием
 * {@code agent_error} и кодом {@code BUSY}; модель для него не вызывается.
 * После завершения хода следующий запрос проходит.
 */
public final class BusyGuardSelfTest {

    public static void main(String[] args) {
        InMemoryConversationStore store = new InMemoryConversationStore();
        store.create(TurnTestSupport.session("s1"));
        GenerationRegistry registry = new GenerationRegistry();
        // Модель отдаёт первую дельту и ждёт освобождения: ход остаётся активным.
        CountDownLatch gate = new CountDownLatch(1);
        TurnTestSupport.FakeModel model = new TurnTestSupport.FakeModel(0, -1, gate, 1,
                "a", "b");
        ExecutorService executor = TurnTestSupport.executor();
        ScheduledExecutorService scheduler = TurnTestSupport.scheduler();
        try {
            List<TurnTestSupport.RecordingEmitter> created = new ArrayList<>();
            ChatController controller = TurnTestSupport.recordingController(store, model,
                    registry, name -> true, executor, scheduler, created);

            controller.send("s1", TurnTestSupport.request("Первый", "req-1"));
            require(registry.busy(), "слот не занят во время хода");
            TurnTestSupport.await("модель начала отвечать", () -> model.calls() >= 1);
            require(model.calls() == 1, "модель вызвана: " + model.calls());

            controller.send("s1", TurnTestSupport.request("Второй", "req-2"));
            require(model.calls() == 1, "для второго запроса модель не должна вызываться");
            require(created.size() == 2, "эмиттеры: " + created.size());
            List<String> busyBlocks = TurnTestSupport.eventBlocks(created.get(1),
                    "agent_error");
            require(busyBlocks.size() == 1, "agent_error BUSY: " + busyBlocks.size());
            String block = busyBlocks.get(0);
            require(block.contains("\"code\":\"BUSY\""),
                    "код BUSY в событии: " + block);
            require(block.contains("Модель занята"),
                    "текст BUSY в событии: " + block);
            require(block.contains("\"retryable\":true"),
                    "retryable в событии: " + block);

            gate.countDown();
            TurnTestSupport.await("первый ход завершился", () -> !registry.busy());

            controller.send("s1", TurnTestSupport.request("Третий", "req-3"));
            TurnTestSupport.await("третий запрос дошёл до модели",
                    () -> model.calls() >= 2);
            require(model.calls() == 2, "третий запрос не дошёл до модели: "
                    + model.calls());
            TurnTestSupport.await("третий ход завершился", () -> !registry.busy());
        } finally {
            executor.shutdownNow();
            scheduler.shutdownNow();
        }
        System.out.println("BusyGuardSelfTest OK");
    }
}
