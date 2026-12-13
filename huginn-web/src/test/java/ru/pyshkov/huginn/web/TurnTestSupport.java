package ru.pyshkov.huginn.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import ru.pyshkov.huginn.agent.AgentService;
import ru.pyshkov.huginn.agent.catalog.ToolCatalog;
import ru.pyshkov.huginn.agent.model.ModelException;
import ru.pyshkov.huginn.agent.runtime.DefaultAgentRuntime;
import ru.pyshkov.huginn.agent.runtime.FactsService;
import ru.pyshkov.huginn.agent.runtime.MemoryPolicy;
import ru.pyshkov.huginn.agent.runtime.ProfileService;
import ru.pyshkov.huginn.agent.runtime.SummaryService;
import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.AgentLimits;
import ru.pyshkov.huginn.core.AgentRuntime;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.Mode;
import ru.pyshkov.huginn.core.ModelCapabilities;
import ru.pyshkov.huginn.core.ModelDescriptor;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.ProfileStore;
import ru.pyshkov.huginn.core.Usage;
import ru.pyshkov.huginn.core.UserProfile;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Общие заглушки самотестов Дня 27: записывающий приёмник событий, медленная
 * модель, профиль в памяти и сборка контроллера. Сети и Ollama нет.
 */
final class TurnTestSupport {

    private TurnTestSupport() {
    }

    /** Одно записанное SSE-событие. */
    record Sent(String name, Object payload) {
    }

    /** Приёмник событий: пишет всё в список и умеет «обрывать» клиента. */
    static final class RecordingSink implements EventSink {
        private final List<Sent> events = Collections.synchronizedList(new ArrayList<>());
        private final Map<String, Integer> counts = new LinkedHashMap<>();
        private final Consumer<Sent> onEvent;
        private volatile String failOn;
        private volatile IOException failure;

        RecordingSink() {
            this(null);
        }

        RecordingSink(Consumer<Sent> onEvent) {
            this.onEvent = onEvent;
        }

        void failOn(String eventName) {
            this.failOn = eventName;
        }

        @Override
        public void send(String name, Object payload) throws IOException {
            Sent sent = new Sent(name, payload);
            events.add(sent);
            synchronized (counts) {
                counts.merge(name, 1, Integer::sum);
            }
            if (onEvent != null) {
                onEvent.accept(sent);
            }
            if (failOn != null && failOn.equals(name)) {
                failure = new IOException("клиент отключился");
                throw failure;
            }
        }

        List<Sent> named(String name) {
            List<Sent> result = new ArrayList<>();
            synchronized (events) {
                for (Sent event : events) {
                    if (event.name().equals(name)) {
                        result.add(event);
                    }
                }
            }
            return result;
        }

        int count(String name) {
            synchronized (counts) {
                return counts.getOrDefault(name, 0);
            }
        }

        @SuppressWarnings("unchecked")
        static Map<String, Object> payload(Sent sent) {
            return (Map<String, Object>) sent.payload();
        }
    }

    /** Эмиттер, записывающий сырые SSE-блоки вместе с именами событий. */
    static final class RecordingEmitter extends SseEmitter {
        private final List<String> blocks = Collections.synchronizedList(new ArrayList<>());

        @Override
        public void send(SseEventBuilder builder) {
            // Одно событие = один SSE-блок: имя, префиксы data и сам payload.
            StringBuilder block = new StringBuilder();
            for (ResponseBodyEmitter.DataWithMediaType entry : builder.build()) {
                block.append(entry.getData());
            }
            blocks.add(block.toString());
        }

        List<String> blocks() {
            synchronized (blocks) {
                return new ArrayList<>(blocks);
            }
        }
    }

    /** Контроллер, который отдаёт записывающие эмиттеры вместо настоящих. */
    static ChatController recordingController(
            ru.pyshkov.huginn.core.ConversationStore store, ModelPort model,
            GenerationRegistry registry, ModelPhaseProbe probe, ExecutorService executor,
            ScheduledExecutorService scheduler, List<RecordingEmitter> created) {
        AgentRuntime runtime = new DefaultAgentRuntime(model,
                ToolCatalog.ofLocal(List.of()));
        AgentService service = new AgentService(store, runtime, model,
                new SummaryService(model, 6, 10, 15),
                new FactsService(model, MemoryPolicy.defaults()), null,
                new ProfileService(new MemoryProfileStore()));
        return new ChatController(service, null, store, null, null, model,
                new GenerationTracker(), registry, probe, executor, scheduler,
                new ObjectMapper(), null) {
            @Override
            SseEmitter newEmitter() {
                RecordingEmitter emitter = new RecordingEmitter();
                created.add(emitter);
                return emitter;
            }
        };
    }

    /** Ищет в сырых SSE-блоках событие с нужным именем. */
    static List<String> eventBlocks(RecordingEmitter emitter, String name) {
        List<String> result = new ArrayList<>();
        for (String block : emitter.blocks()) {
            if (block.contains("event:" + name + "\n")) {
                result.add(block);
            }
        }
        return result;
    }

    /**
     * Заглушка модели: медленные дельты, пауза и обрыв после части ответа.
     */
    static final class FakeModel implements ModelPort {
        private final String[] deltas;
        private final long delayMs;
        private final int failAfter;
        private final CountDownLatch gate;
        private final int gateAfter;
        private final AtomicInteger calls = new AtomicInteger();

        FakeModel(String... deltas) {
            this(0, -1, null, 0, deltas);
        }

        FakeModel(long delayMs, String... deltas) {
            this(delayMs, -1, null, 0, deltas);
        }

        FakeModel(long delayMs, int failAfter, CountDownLatch gate, int gateAfter,
                  String... deltas) {
            this.deltas = deltas;
            this.delayMs = delayMs;
            this.failAfter = failAfter;
            this.gate = gate;
            this.gateAfter = gateAfter;
        }

        static FakeModel failing(ModelException failure) {
            FakeModel model = new FakeModel(10, 2, null, 0, "a", "b", "c", "d", "e");
            model.failure = failure;
            return model;
        }

        private volatile ModelException failure;

        @Override
        public ModelDescriptor descriptor() {
            return new ModelDescriptor("fake", "ollama", "fake", Mode.LOCAL,
                    new ModelCapabilities(true, false, true, false, false, false),
                    8192, null);
        }

        @Override
        public ChatResult chat(ChatCommand command) {
            return chat(command, event -> {
            });
        }

        @Override
        public ChatResult chat(ChatCommand command, Consumer<AgentEvent> events) {
            calls.incrementAndGet();
            StringBuilder content = new StringBuilder();
            int emitted = 0;
            for (String delta : deltas) {
                if (delayMs > 0) {
                    sleep(delayMs);
                }
                if (failure != null && emitted >= failAfter) {
                    throw failure;
                }
                if (gate != null && emitted == gateAfter) {
                    await(gate);
                }
                content.append(delta);
                emitted++;
                events.accept(new AgentEvent.ModelDelta(delta));
            }
            if (failure != null && emitted >= failAfter) {
                throw failure;
            }
            return new ChatResult(content.toString(), List.of(), "stop",
                    new Usage(1, emitted, null, 1L));
        }

        int calls() {
            return calls.get();
        }

        private static void sleep(long ms) {
            try {
                Thread.sleep(ms);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Прервано", e);
            }
        }

        private static void await(CountDownLatch latch) {
            try {
                if (!latch.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Модель не дождалась освобождения");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Ожидание прервано", e);
            }
        }
    }

    /** Профиль в памяти: ProfileService при создании сохраняет профиль по умолчанию. */
    static final class MemoryProfileStore implements ProfileStore {
        private UserProfile current = new UserProfile(null, "Профиль 1", "detailed", "code",
                "formal", "", "", true, true, null, null);

        @Override
        public List<UserProfile> list() {
            return List.of(current);
        }

        @Override
        public Optional<UserProfile> find(String id) {
            return Optional.empty();
        }

        @Override
        public Optional<UserProfile> active() {
            return Optional.of(current);
        }

        @Override
        public UserProfile save(UserProfile profile) {
            current = profile;
            return profile;
        }

        @Override
        public void activate(String id) {
        }

        @Override
        public void delete(String id) {
        }
    }

    /** Сессия для ходов: обычная стратегия full, режим LOCAL. */
    static AgentSession session(String id) {
        Instant now = Instant.now();
        return new AgentSession(id, "тест", Mode.LOCAL, "fake", "full", List.of(),
                Map.of(), null, 0, AgentLimits.defaults(), now, now);
    }

    static ChatController controller(ru.pyshkov.huginn.core.ConversationStore store,
                                     ModelPort model, GenerationRegistry registry,
                                     ModelPhaseProbe probe, ExecutorService executor,
                                     ScheduledExecutorService scheduler) {
        AgentRuntime runtime = new DefaultAgentRuntime(model,
                ToolCatalog.ofLocal(List.of()));
        AgentService service = new AgentService(store, runtime, model,
                new SummaryService(model, 6, 10, 15),
                new FactsService(model, MemoryPolicy.defaults()), null,
                new ProfileService(new MemoryProfileStore()));
        return new ChatController(service, null, store, null, null, model,
                new GenerationTracker(), registry, probe, executor, scheduler,
                new ObjectMapper(), null);
    }

    static ExecutorService executor() {
        return Executors.newCachedThreadPool();
    }

    static ScheduledExecutorService scheduler() {
        return Executors.newSingleThreadScheduledExecutor();
    }

    static ChatController.MessageRequest request(String content, String requestId) {
        return new ChatController.MessageRequest(content, false, "full", "structural",
                requestId);
    }

    /** Платформенный сон без проверок: самотесты ждут события по такту. */
    static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Ждёт выполнения условия, но не дольше таймаута. */
    static void await(String what, java.util.function.BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            sleepQuietly(10);
        }
        throw new AssertionError("Не дождались: " + what);
    }

    static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
