package ru.pyshkov.huginn.agent.hybrid;

import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.GenerationCancelledException;
import ru.pyshkov.huginn.core.ModelMetrics;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.ProviderOptions;
import ru.pyshkov.huginn.core.Role;
import ru.pyshkov.huginn.core.Usage;

import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;

/**
 * Чистая логика одного гибридного хода: маршрут, локальный вызов, проверка,
 * решение об облаке, облачный вызов и метрики.
 *
 * <p>Отмена пробрасывается. Ошибка модели не глотается: если ответа нет,
 * исключение уходит наверх; если локальный ответ уже есть, возвращается
 * {@link HybridOutcome} с полем {@code error}.</p>
 */
public final class HybridEngine {

    private static final String PURPOSE_LOCAL = "hybrid-local";
    private static final String PURPOSE_CLOUD = "hybrid-cloud";
    private static final String PURPOSE_WARMUP = "hybrid-warmup";

    /** Ответ прогрева не нужен: хватает загрузки модели в память. */
    private static final int WARMUP_MAX_TOKENS = 8;

    private final HybridConfig config;
    private final ModelPort local;
    private final ModelPort cloud;
    private final HybridCost cost;
    private final HybridRouter router = new HybridRouter();
    private final HybridValidator validator = new HybridValidator();

    public HybridEngine(HybridConfig config, ModelPort local, ModelPort cloud,
                        HybridCost cost) {
        if (config == null) {
            throw new IllegalArgumentException("Конфигурация Дня 30 обязательна");
        }
        if (local == null) {
            throw new IllegalArgumentException("Локальная модель обязательна");
        }
        if (cloud == null) {
            throw new IllegalArgumentException("Облачная модель обязательна");
        }
        if (cost == null) {
            throw new IllegalArgumentException("Расчёт стоимости обязателен");
        }
        this.config = config;
        this.local = local;
        this.cloud = cloud;
        this.cost = cost;
    }

    /**
     * Прогревает локальную модель: первый запрос после простоя загружает её
     * 10–20 с и в прогоне выглядел бы зависанием на первом вопросе.
     *
     * <p>Содержимое ответа не важно, в результаты и счётчики прогрев не входит.
     * Ошибка модели не глотается: прогон без локальной модели не начинается.</p>
     */
    public void warmUp() {
        AgentMessage user = new AgentMessage("hybrid-warmup", Role.USER, "ping",
                List.of(), null, null, null, Instant.now());
        ChatCommand command = new ChatCommand(List.of(user), List.of(), 0.0,
                WARMUP_MAX_TOKENS, true, List.of(), PURPOSE_WARMUP,
                ProviderOptions.NONE);
        local.chat(command, event -> {
        });
    }

    /**
     * Выполняет ход.
     *
     * @param query          запрос прогона
     * @param cloudAvailable доступно ли облако
     * @param events         приёмник событий модели
     * @return итог хода
     */
    public HybridOutcome run(HybridQuery query, boolean cloudAvailable,
                             Consumer<AgentEvent> events) {
        if (query == null) {
            throw new IllegalArgumentException("Запрос Дня 30 обязателен");
        }
        Consumer<AgentEvent> sink = events == null ? event -> {
        } : events;
        HybridRouter.Decision decision = router.route(query.text(), cloudAvailable,
                config.localNumCtx(), config.budgetReserveTokens());
        long started = System.nanoTime();
        if (decision.route() == HybridRouter.Route.CLOUD) {
            ChatResult result = cloudCall(query);
            return cloudOutcome(query, decision, result, started, null, null,
                    cloudAvailable, null, sink);
        }
        ChatResult localResult = localCall(query);
        String localAnswer = content(localResult);
        ChatCommand localCommand = command(query, false);
        String finishReason = localResult == null ? null : localResult.finishReason();
        HybridValidator.Validation validation = validator.validate(localAnswer,
                query.expect(), finishReason, minChars(query));
        if (validation.ok()) {
            return localOutcome(query, decision, localAnswer, validation, started,
                    localResult, localCommand, cloudAvailable, null, sink);
        }
        if (!decision.cloudForbidden() && cloudAvailable) {
            ChatResult cloudResult;
            try {
                cloudResult = cloudCall(query);
            } catch (GenerationCancelledException e) {
                throw e;
            } catch (RuntimeException e) {
                // Облако не ответило: пользователь получает локальный ответ и
                // причину отказа, прогон не валится.
                String error = "Облако недоступно: " + message(e);
                return localOutcome(query, decision, localAnswer, validation, started,
                        localResult, localCommand, cloudAvailable, error, sink);
            }
            return cloudOutcome(query, decision, cloudResult, started, localAnswer,
                    validation, cloudAvailable, localResult, sink);
        }
        return localOutcome(query, decision, localAnswer, validation, started,
                localResult, localCommand, cloudAvailable, null, sink);
    }

    /**
     * Локальный вызов. События провайдера не пробрасываются: в чат уходит
     * только проверенный итоговый ответ, иначе при переходе в облако в пузыре
     * остался бы отброшенный локальный текст.
     */
    private ChatResult localCall(HybridQuery query) {
        return local.chat(command(query, false), event -> {
        });
    }

    /** Облачный вызов: события провайдера тоже не пробрасываются. */
    private ChatResult cloudCall(HybridQuery query) {
        return cloud.chat(command(query, true), event -> {
        });
    }

    private ChatCommand command(HybridQuery query, boolean cloudRoute) {
        int maxTokens = cloudRoute
                ? config.cloudMaxOutputTokens() : config.localMaxOutputTokens();
        ProviderOptions options = cloudRoute
                ? ProviderOptions.NONE
                : new ProviderOptions(config.localNumCtx(), null, null);
        AgentMessage user = new AgentMessage("hybrid-user-" + query.id(), Role.USER,
                query.text(), List.of(), null, null, null, Instant.now());
        return new ChatCommand(List.of(user), List.of(), config.temperature(),
                maxTokens, true, List.of(),
                cloudRoute ? PURPOSE_CLOUD : PURPOSE_LOCAL, options);
    }

    private HybridOutcome localOutcome(HybridQuery query,
                                       HybridRouter.Decision decision,
                                       String answer,
                                       HybridValidator.Validation validation,
                                       long started, ChatResult result,
                                       ChatCommand command, boolean cloudAvailable,
                                       String error, Consumer<AgentEvent> events) {
        int promptChars = promptChars(command);
        int promptTokens = promptTokens(result, command);
        int completionTokens = completionTokens(result, answer);
        long latencyMs = latency(started);
        int localPromptTokens = HybridCost.estimateTokens(promptChars);
        int localAnswerTokens = HybridCost.estimateTokens(answer.length());
        HybridOutcome outcome = new HybridOutcome(query.id(), query.category(),
                query.expect().route(), HybridOutcome.LOCAL, decision.reason(), true,
                validation.ok(), validation.code(), answer, latencyMs, promptTokens,
                completionTokens, 0.0,
                HybridCost.round4(cost.allCloudCost(promptChars, answer.length())),
                promptChars, localPromptTokens, localAnswerTokens, cloudAvailable,
                error);
        emitAnswer(answer, promptTokens, completionTokens, latencyMs,
                config.localModel(), config.localNumCtx(), events);
        return outcome;
    }

    private HybridOutcome cloudOutcome(HybridQuery query,
                                       HybridRouter.Decision decision,
                                       ChatResult result, long started,
                                       String localAnswer,
                                       HybridValidator.Validation validation,
                                       boolean cloudAvailable,
                                       ChatResult localResult,
                                       Consumer<AgentEvent> events) {
        String answer = content(result);
        ChatCommand command = command(query, true);
        int promptTokens = promptTokens(result, command);
        int completionTokens = completionTokens(result, answer);
        long latencyMs = latency(started);
        double cloudCost = HybridCost.round4(cost.requestCost(promptTokens,
                completionTokens));
        String reason = decision.reason();
        String validationCode = HybridValidator.OK;
        if (localAnswer != null && validation != null) {
            reason = validation.code();
            validationCode = validation.code();
        }
        int promptChars = query.text().length();
        int localPromptTokens = HybridCost.estimateTokens(promptChars);
        int localAnswerTokens = localAnswer == null ? 0
                : HybridCost.estimateTokens(localAnswer.length());
        HybridOutcome outcome = new HybridOutcome(query.id(), query.category(),
                query.expect().route(), HybridOutcome.CLOUD, reason,
                localAnswer != null, validation != null && validation.ok(), validationCode,
                answer, latencyMs, promptTokens, completionTokens, cloudCost,
                cloudCost, promptChars, localPromptTokens, localAnswerTokens,
                cloudAvailable, null);
        emitAnswer(answer, promptTokens, completionTokens, latencyMs,
                config.cloudModel(), 0, events);
        return outcome;
    }

    private void emitAnswer(String answer, int promptTokens, int completionTokens,
                            long latencyMs, String model, int numCtx,
                            Consumer<AgentEvent> events) {
        events.accept(new AgentEvent.ModelDelta(answer));
        ModelMetrics metrics = new ModelMetrics(0, 0, 0, latencyMs, 0, promptTokens,
                completionTokens, numCtx, model, null, 0);
        Usage usage = new Usage(promptTokens, completionTokens, null, latencyMs, metrics);
        events.accept(new AgentEvent.UsageUpdated(usage));
    }

    private static String content(ChatResult result) {
        if (result == null || result.content() == null) {
            return "";
        }
        return result.content();
    }

    private static int promptChars(ChatCommand command) {
        int chars = 0;
        for (AgentMessage message : command.messages()) {
            chars += message.content() == null ? 0 : message.content().length();
        }
        return chars;
    }

    private static int promptTokens(ChatResult result, ChatCommand command) {
        if (result != null && result.metrics() != null
                && result.metrics().promptEvalCount() > 0) {
            return result.metrics().promptEvalCount();
        }
        if (result != null && result.usage() != null
                && result.usage().promptTokens() != null
                && result.usage().promptTokens() > 0) {
            return result.usage().promptTokens();
        }
        return HybridCost.estimateTokens(promptChars(command));
    }

    private static int completionTokens(ChatResult result, String answer) {
        if (result != null && result.metrics() != null
                && result.metrics().evalCount() > 0) {
            return result.metrics().evalCount();
        }
        if (result != null && result.usage() != null
                && result.usage().completionTokens() != null
                && result.usage().completionTokens() > 0) {
            return result.usage().completionTokens();
        }
        return HybridCost.estimateTokens(answer == null ? 0 : answer.length());
    }

    private static int minChars(HybridQuery query) {
        return query.expect() == null ? 0 : query.expect().minChars();
    }

    private static long latency(long started) {
        return Math.max(0, (System.nanoTime() - started) / 1_000_000);
    }

    private static String message(Throwable e) {
        String text = e.getMessage();
        return text == null || text.isBlank() ? e.getClass().getSimpleName() : text;
    }
}
