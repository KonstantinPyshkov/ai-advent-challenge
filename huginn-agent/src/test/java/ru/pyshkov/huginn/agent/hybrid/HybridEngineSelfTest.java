package ru.pyshkov.huginn.agent.hybrid;

import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.GenerationCancelledException;
import ru.pyshkov.huginn.core.Mode;
import ru.pyshkov.huginn.core.ModelCapabilities;
import ru.pyshkov.huginn.core.ModelDescriptor;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.Pricing;
import ru.pyshkov.huginn.core.Role;
import ru.pyshkov.huginn.core.Usage;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Самотест чистой логики гибридного хода Дня 30. */
public final class HybridEngineSelfTest {

    public static void main(String[] args) {
        localOnly();
        localFailureFallsBackToCloud();
        privateNeverGoesToCloud();
        offlineNeverGoesToCloud();
        cloudFailureKeepsLocalAnswer();
        localErrorWithoutAnswerIsRethrown();
        cancellationIsRethrown();
        longContextGoesStraightToCloud();
        longContextCloudFailureIsRethrown();
        warmUpCallsLocalPort();
        warmUpFailureIsRethrown();
        System.out.println("HybridEngineSelfTest OK");
    }

    private static void localOnly() {
        FakePort local = new FakePort("391", "stop");
        FakePort cloud = new FakePort("облако", "stop");
        List<AgentEvent> events = new ArrayList<>();
        HybridOutcome outcome = engine(local, cloud).run(simple(), true, events::add);
        require(outcome.route().equals(HybridOutcome.LOCAL), "route: " + outcome.route());
        require(HybridRouter.LOCAL_FIRST.equals(outcome.reason()),
                "reason: " + outcome.reason());
        require(outcome.localAttempt() && outcome.localValid(), "localAttempt/valid");
        require(HybridValidator.OK.equals(outcome.validationCode()),
                "validationCode: " + outcome.validationCode());
        require("391".equals(outcome.answer()), "answer: " + outcome.answer());
        require(cloud.calls == 0, "облако вызвано: " + cloud.calls);
        require(local.calls == 1, "локальных вызовов: " + local.calls);
        require(outcome.costRub() == 0.0, "локальная стоимость: " + outcome.costRub());
        require(outcome.allCloudRub() > 0.0, "allCloudRub: " + outcome.allCloudRub());
        require(outcome.fullyLocal(), "ход не полностью локальный");
        require(modelEvent(events, "391"), "нет model_delta с ответом");
        require(usageEvent(events) != null, "нет usage-события");
        ChatCommand command = local.commands.get(0);
        require(command.maxTokens() == 400, "локальный maxTokens: "
                + command.maxTokens());
        require(command.options() != null && command.options().numCtx() == 8192,
                "локальный numCtx");
    }

    private static void localFailureFallsBackToCloud() {
        FakePort local = new FakePort("неверно", "stop");
        FakePort cloud = new FakePort("391", "stop");
        List<AgentEvent> events = new ArrayList<>();
        HybridOutcome outcome = engine(local, cloud).run(simple(), true, events::add);
        require(outcome.route().equals(HybridOutcome.CLOUD),
                "route: " + outcome.route());
        require(HybridValidator.MISSING_FACTS.equals(outcome.reason()),
                "reason: " + outcome.reason());
        require(outcome.localAttempt(), "localAttempt");
        require(!outcome.localValid(), "localValid");
        require("391".equals(outcome.answer()), "answer: " + outcome.answer());
        require(local.calls == 1 && cloud.calls == 1,
                "вызовы: local=" + local.calls + " cloud=" + cloud.calls);
        require(outcome.costRub() > 0.0, "стоимость облака: " + outcome.costRub());
        require(Math.abs(outcome.allCloudRub() - outcome.costRub()) < 1e-9,
                "allCloudRub != costRub");
        require(modelEvent(events, "391"), "нет model_delta облака");
        ChatCommand command = cloud.commands.get(0);
        require(command.maxTokens() == 900, "облачный maxTokens: "
                + command.maxTokens());
    }

    private static void privateNeverGoesToCloud() {
        HybridQuery query = new HybridQuery("private-1", "private",
                "Мой телефон +7 916 000-00-00, сократи резюме.",
                "Мой телефон +7 916 000-00-00, сократи резюме.",
                new HybridExpect(HybridExpect.LOCAL_ONLY, List.of(List.of("факт")),
                        null, List.of(), null, null, null, 1));
        FakePort local = new FakePort("совсем неверно", "stop");
        FakePort cloud = new FakePort("факт", "stop");
        HybridOutcome outcome = engine(local, cloud).run(query, true, event -> {
        });
        require(outcome.route().equals(HybridOutcome.LOCAL),
                "приватный ушёл в облако: " + outcome.route());
        require(HybridRouter.PRIVATE.equals(outcome.reason()),
                "reason: " + outcome.reason());
        require(!outcome.localValid(), "localValid приватного провала");
        require(cloud.calls == 0, "облако вызвано для приватного");
        require("совсем неверно".equals(outcome.answer()), "локальный ответ потерян");
        require(outcome.fullyLocal(),
                "приватный провал не считается полностью локальным");
    }

    private static void offlineNeverGoesToCloud() {
        FakePort local = new FakePort("неверно", "stop");
        FakePort cloud = new FakePort("391", "stop");
        HybridOutcome outcome = engine(local, cloud).run(simple(), false, event -> {
        });
        require(outcome.route().equals(HybridOutcome.LOCAL), "офлайн ушёл в облако");
        require(HybridRouter.OFFLINE.equals(outcome.reason()),
                "reason: " + outcome.reason());
        require(cloud.calls == 0, "облако вызвано в офлайне: " + cloud.calls);
        require(!outcome.cloudAvailable(), "cloudAvailable в офлайне");
    }

    private static void cloudFailureKeepsLocalAnswer() {
        FakePort local = new FakePort("неверно", "stop");
        FakePort cloud = new FakePort("391", "stop");
        cloud.failure = new IllegalStateException("boom");
        HybridOutcome outcome = engine(local, cloud).run(simple(), true, event -> {
        });
        require(outcome.route().equals(HybridOutcome.LOCAL),
                "при сбое облака потерян локальный ответ: " + outcome.route());
        require(outcome.error() != null && outcome.error().contains("boom"),
                "нет причины сбоя облака: " + outcome.error());
        require("неверно".equals(outcome.answer()), "локальный ответ: "
                + outcome.answer());
        require(outcome.costRub() == 0.0, "стоимость при сбое облака");
        require(!outcome.fullyLocal(),
                "ход с ошибкой облака учтён как полностью локальный");
    }

    private static void localErrorWithoutAnswerIsRethrown() {
        FakePort local = new FakePort("391", "stop");
        local.failure = new IllegalStateException("локальная модель упала");
        FakePort cloud = new FakePort("391", "stop");
        try {
            engine(local, cloud).run(simple(), true, event -> {
            });
            throw new AssertionError("ожидалось исключение локальной модели");
        } catch (IllegalStateException e) {
            require(e.getMessage().contains("упала"), "сообщение: " + e.getMessage());
            require(cloud.calls == 0, "облако вызвано после сбоя локальной модели");
        }
    }

    private static void cancellationIsRethrown() {
        FakePort local = new FakePort("391", "stop");
        local.cancelled = true;
        FakePort cloud = new FakePort("391", "stop");
        try {
            engine(local, cloud).run(simple(), true, event -> {
            });
            throw new AssertionError("ожидалась отмена");
        } catch (GenerationCancelledException e) {
            require("user".equals(e.reason()), "причина отмены: " + e.reason());
        }
    }

    private static void longContextGoesStraightToCloud() {
        HybridQuery query = new HybridQuery("long-1", "long",
                "Сколько разделов в документе? Ответь числом.",
                "а".repeat(23_361),
                new HybridExpect(HybridExpect.CLOUD, List.of(List.of("12")), null,
                        List.of(), null, null, null, 1));
        FakePort local = new FakePort("12", "stop");
        FakePort cloud = new FakePort("12", "stop");
        List<AgentEvent> events = new ArrayList<>();
        HybridOutcome outcome = engine(local, cloud).run(query, true, events::add);
        require(outcome.route().equals(HybridOutcome.CLOUD), "route: " + outcome.route());
        require(HybridRouter.LONG_CONTEXT.equals(outcome.reason()),
                "reason: " + outcome.reason());
        require(!outcome.localAttempt(), "localAttempt длинного");
        require(!outcome.localValid(), "localValid длинного");
        require(local.calls == 0, "локальный вызов для длинного: " + local.calls);
        require(cloud.calls == 1, "облачных вызовов: " + cloud.calls);
        require(outcome.promptTokens() > 0, "promptTokens: " + outcome.promptTokens());
        require(modelEvent(events, "12"), "нет model_delta длинного");
    }

    private static void longContextCloudFailureIsRethrown() {
        HybridQuery query = new HybridQuery("long-1", "long", "Сколько разделов?",
                "а".repeat(23_361), new HybridExpect(HybridExpect.CLOUD,
                        List.of(List.of("12")), null, List.of(), null, null, null, 1));
        FakePort local = new FakePort("12", "stop");
        FakePort cloud = new FakePort("12", "stop");
        cloud.failure = new IllegalStateException("облако упало");
        try {
            engine(local, cloud).run(query, true, event -> {
            });
            throw new AssertionError("ожидалось исключение облака");
        } catch (IllegalStateException e) {
            require(e.getMessage().contains("упало"), "сообщение: " + e.getMessage());
        }
    }

    private static void warmUpCallsLocalPort() {
        FakePort local = new FakePort("ok", "stop");
        FakePort cloud = new FakePort("облако", "stop");
        HybridEngine engine = engine(local, cloud);
        engine.warmUp();
        require(local.calls == 1, "локальных вызовов прогрева: " + local.calls);
        require(cloud.calls == 0, "прогрев ушёл в облако");
        ChatCommand command = local.commands.get(0);
        require("hybrid-warmup".equals(command.purpose()),
                "purpose прогрева: " + command.purpose());
        require(command.maxTokens() == 8,
                "maxTokens прогрева: " + command.maxTokens());
        require(command.temperature() == 0.0,
                "temperature прогрева: " + command.temperature());
        require(command.messages().size() == 1
                        && "ping".equals(command.messages().get(0).content()),
                "сообщение прогрева: " + command.messages());
        require(command.messages().get(0).role() == Role.USER, "роль прогрева");
        engine.run(simple(), true, event -> {
        });
        require(local.calls == 2, "после прогрева локальных вызовов: "
                + local.calls);
    }

    private static void warmUpFailureIsRethrown() {
        FakePort local = new FakePort("ok", "stop");
        local.failure = new IllegalStateException("модель не загрузилась");
        FakePort cloud = new FakePort("ok", "stop");
        try {
            engine(local, cloud).warmUp();
            throw new AssertionError("ошибка прогрева проглочена");
        } catch (IllegalStateException e) {
            require(e.getMessage().contains("не загрузилась"),
                    "сообщение: " + e.getMessage());
            require(cloud.calls == 0, "облако вызвано при прогреве");
        }
    }

    private static HybridEngine engine(ModelPort local, ModelPort cloud) {
        return new HybridEngine(config(), local, cloud, new HybridCost(
                new Pricing(new BigDecimal("0.15"), new BigDecimal("0.60"), "USD"),
                HybridCost.DEFAULT_USD_RUB));
    }

    private static HybridConfig config() {
        return new HybridConfig(1, true, "local-model", 8192, 400, "cloud-model", 900,
                120, 300, 1500, 5000, 1, 400, 0.0, "http://127.0.0.1:1",
                Map.of(HybridConfig.SCENARIO_RUN, new HybridConfig.Scenario("run",
                                "config/day30/queries.json", "target/day30-out.json", null),
                        HybridConfig.SCENARIO_SMOKE, new HybridConfig.Scenario("smoke",
                                "config/day30/queries.json", "target/day30-smoke.json",
                                null)),
                null);
    }

    private static HybridQuery simple() {
        return new HybridQuery("simple-1", "simple", "Сколько будет 17 × 23?",
                "Сколько будет 17 × 23? Ответь одним числом.",
                new HybridExpect(HybridExpect.LOCAL_OR_CLOUD, List.of(List.of("391")),
                        null, List.of(), null, null, null, 1));
    }

    private static boolean modelEvent(List<AgentEvent> events, String text) {
        for (AgentEvent event : events) {
            if (event instanceof AgentEvent.ModelDelta delta
                    && text.equals(delta.text())) {
                return true;
            }
        }
        return false;
    }

    private static Usage usageEvent(List<AgentEvent> events) {
        for (AgentEvent event : events) {
            if (event instanceof AgentEvent.UsageUpdated updated) {
                return updated.usage();
            }
        }
        return null;
    }

    private static final class FakePort implements ModelPort {
        private final String answer;
        private final String finishReason;
        private final List<ChatCommand> commands = new ArrayList<>();
        private int calls;
        private RuntimeException failure;
        private boolean cancelled;

        private FakePort(String answer, String finishReason) {
            this.answer = answer;
            this.finishReason = finishReason;
        }

        @Override
        public ModelDescriptor descriptor() {
            return new ModelDescriptor("fake", "fake", "fake", Mode.LOCAL,
                    new ModelCapabilities(false, false, true, false, false, false),
                    8192, new Pricing(new BigDecimal("0.15"), new BigDecimal("0.60"),
                    "USD"));
        }

        @Override
        public ChatResult chat(ChatCommand command) {
            calls++;
            commands.add(command);
            if (cancelled) {
                throw new GenerationCancelledException("user");
            }
            if (failure != null) {
                throw failure;
            }
            Usage usage = new Usage(10, 5, null, 5L);
            return new ChatResult(answer, List.of(), finishReason, usage);
        }

        @Override
        public ChatResult chat(ChatCommand command, Consumer<AgentEvent> events) {
            return chat(command);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
