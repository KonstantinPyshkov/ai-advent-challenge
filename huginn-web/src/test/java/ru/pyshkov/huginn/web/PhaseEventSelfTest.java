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
 * Такт фаз по состоянию {@code /api/ps} на старте хода. Холодная модель:
 * {@code LOADING} (проба одна) до первого токена, без промежуточного
 * {@code PROMPT}, затем {@code GENERATING}. Тёплая модель: сразу {@code PROMPT}.
 * После финала такт прекращается; обрыв записи в эмиттер даёт отмену с
 * причиной {@code client}.
 */
public final class PhaseEventSelfTest {

    public static void main(String[] args) throws Exception {
        InMemoryConversationStore store = new InMemoryConversationStore();
        store.create(TurnTestSupport.session("s1"));
        store.create(TurnTestSupport.session("s2"));
        store.create(TurnTestSupport.session("s3"));
        GenerationRegistry registry = new GenerationRegistry();
        ExecutorService executor = TurnTestSupport.executor();
        ScheduledExecutorService scheduler = TurnTestSupport.scheduler();
        try {
            coldStart(store, registry, executor, scheduler);
            warmStart(store, registry, executor, scheduler);
            emitterBroken(store, registry, executor, scheduler);
        } finally {
            executor.shutdownNow();
            scheduler.shutdownNow();
        }
        System.out.println("PhaseEventSelfTest OK");
    }

    /** Модели не было в памяти: LOADING до первого токена, проба одна. */
    private static void coldStart(InMemoryConversationStore store,
                                  GenerationRegistry registry, ExecutorService executor,
                                  ScheduledExecutorService scheduler) throws Exception {
        AtomicInteger probes = new AtomicInteger();
        ModelPhaseProbe probe = name -> {
            probes.incrementAndGet();
            return false;
        };
        // Быстрая генерация: переход в GENERATING не должен потеряться между тактами.
        TurnTestSupport.FakeModel model = new TurnTestSupport.FakeModel(0,
                "a", "b", "c");
        ChatController controller = TurnTestSupport.controller(store, model, registry,
                probe, executor, scheduler);
        controller.phaseTickMs(700);

        GenerationRegistry.Generation generation = registry.begin("phase-cold", "s1",
                "fake");
        TurnTestSupport.RecordingSink sink = new TurnTestSupport.RecordingSink();
        CountDownLatch done = new CountDownLatch(1);
        controller.startTurn("s1", TurnTestSupport.request("Вопрос", "phase-cold"),
                generation, sink, new AtomicBoolean(false), done::countDown);
        require(done.await(5, TimeUnit.SECONDS), "холодный ход не завершился");

        List<TurnTestSupport.Sent> phases = sink.named("phase");
        require(!phases.isEmpty(), "события phase не пришли");
        require(PhaseTicker.LOADING.equals(phaseOf(phases.get(0))),
                "первая фаза: " + phaseOf(phases.get(0)));
        boolean prompt = false;
        boolean generating = false;
        long lastPhaseElapsed = -1;
        for (TurnTestSupport.Sent event : phases) {
            Map<String, Object> payload = TurnTestSupport.RecordingSink.payload(event);
            require(payload.get("elapsedMs") != null, "нет elapsedMs");
            require(payload.get("phaseElapsedMs") != null, "нет phaseElapsedMs");
            require("fake".equals(payload.get("model")), "модель в фазе: "
                    + payload.get("model"));
            String phase = String.valueOf(payload.get("phase"));
            prompt |= PhaseTicker.PROMPT.equals(phase);
            generating |= PhaseTicker.GENERATING.equals(phase);
            lastPhaseElapsed = ((Number) payload.get("phaseElapsedMs")).longValue();
        }
        require(!prompt, "холодная загрузка не должна показывать PROMPT");
        require(generating, "не было фазы GENERATING");
        require(lastPhaseElapsed >= 0, "нет phaseElapsedMs у последней фазы");
        require(probes.get() == 1, "проверок /api/ps: " + probes.get()
                + ", ожидалась одна на старте");

        int atFinal = sink.count("phase");
        TurnTestSupport.sleepQuietly(220);
        require(sink.count("phase") == atFinal,
                "такт продолжился после финала: " + atFinal + " → "
                        + sink.count("phase"));
    }

    /** Модель уже в памяти: PROMPT до первого токена, затем GENERATING. */
    private static void warmStart(InMemoryConversationStore store,
                                  GenerationRegistry registry, ExecutorService executor,
                                  ScheduledExecutorService scheduler) throws Exception {
        AtomicInteger probes = new AtomicInteger();
        ModelPhaseProbe probe = name -> {
            probes.incrementAndGet();
            return true;
        };
        TurnTestSupport.FakeModel model = new TurnTestSupport.FakeModel(120,
                "a", "b", "c");
        ChatController controller = TurnTestSupport.controller(store, model, registry,
                probe, executor, scheduler);
        controller.phaseTickMs(30);

        GenerationRegistry.Generation generation = registry.begin("phase-warm", "s2",
                "fake");
        TurnTestSupport.RecordingSink sink = new TurnTestSupport.RecordingSink();
        CountDownLatch done = new CountDownLatch(1);
        controller.startTurn("s2", TurnTestSupport.request("Вопрос", "phase-warm"),
                generation, sink, new AtomicBoolean(false), done::countDown);
        require(done.await(5, TimeUnit.SECONDS), "тёплый ход не завершился");

        List<TurnTestSupport.Sent> phases = sink.named("phase");
        require(PhaseTicker.PROMPT.equals(phaseOf(phases.get(0))),
                "первая фаза тёплого старта: " + phaseOf(phases.get(0)));
        boolean loading = false;
        boolean generating = false;
        for (TurnTestSupport.Sent event : phases) {
            String phase = phaseOf(event);
            loading |= PhaseTicker.LOADING.equals(phase);
            generating |= PhaseTicker.GENERATING.equals(phase);
        }
        require(!loading, "тёплая модель не должна показывать LOADING");
        require(generating, "не было фазы GENERATING");
        require(probes.get() == 1, "проверок /api/ps тёплого старта: " + probes.get());
    }

    /** Обрыв записи в эмиттер: такт ставит отмену с причиной client. */
    private static void emitterBroken(InMemoryConversationStore store,
                                      GenerationRegistry registry,
                                      ExecutorService executor,
                                      ScheduledExecutorService scheduler) throws Exception {
        TurnTestSupport.RecordingSink broken = new TurnTestSupport.RecordingSink();
        broken.failOn("phase");
        GenerationRegistry.Generation generation = registry.begin("phase-broken", "s3",
                "fake");
        TurnTestSupport.FakeModel slow = new TurnTestSupport.FakeModel(120,
                "a", "b", "c");
        ChatController controller = TurnTestSupport.controller(store, slow, registry,
                name -> true, executor, scheduler);
        controller.phaseTickMs(30);
        CountDownLatch done = new CountDownLatch(1);
        controller.startTurn("s3", TurnTestSupport.request("Вопрос", "phase-broken"),
                generation, broken, new AtomicBoolean(false), done::countDown);
        require(done.await(5, TimeUnit.SECONDS), "ход с обрывом не завершился");

        require("client".equals(generation.cancelReason()),
                "причина отмены: " + generation.cancelReason());
        require(!registry.busy(), "слот не освободился после обрыва");
        AgentSession saved = store.find("s3").orElseThrow();
        AgentMessage assistant = saved.messages().stream()
                .filter(message -> message.role() == Role.ASSISTANT)
                .reduce((a, b) -> b).orElseThrow();
        require(assistant.status() == MessageStatus.CANCELLED_CLIENT,
                "статус: " + assistant.status());
    }

    private static String phaseOf(TurnTestSupport.Sent event) {
        return String.valueOf(TurnTestSupport.RecordingSink.payload(event).get("phase"));
    }
}
