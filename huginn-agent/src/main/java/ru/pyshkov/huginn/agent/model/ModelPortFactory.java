package ru.pyshkov.huginn.agent.model;

import ru.pyshkov.huginn.core.ModelPort;

import java.nio.file.Path;
import java.time.Duration;

/**
 * Собирает порт модели так же, как это делает Spring-конфигурация,
 * но без зависимости от Spring: нужен сервису переключения моделей.
 */
public final class ModelPortFactory {

    private final String ollamaUrl;
    private final String deepSeekUrl;
    private final String deepSeekKey;
    private final Duration timeout;
    private final boolean think;
    private final int defaultContextLimit;
    private final int defaultNumCtx;
    private final int reasoningLevel;
    private final boolean deepSeekReasoning;
    private final String deepSeekReasoningEffort;
    private final Path requestsDir;
    private final int keepFiles;

    public ModelPortFactory(String ollamaUrl, String deepSeekUrl, String deepSeekKey,
                            Duration timeout, boolean think, int defaultContextLimit,
                            int defaultNumCtx, int reasoningLevel, boolean deepSeekReasoning,
                            Path requestsDir, int keepFiles) {
        this(ollamaUrl, deepSeekUrl, deepSeekKey, timeout, think, defaultContextLimit,
                defaultNumCtx, reasoningLevel, deepSeekReasoning, null, requestsDir, keepFiles);
    }

    public ModelPortFactory(String ollamaUrl, String deepSeekUrl, String deepSeekKey,
                            Duration timeout, boolean think, int defaultContextLimit,
                            int defaultNumCtx, int reasoningLevel, boolean deepSeekReasoning,
                            String deepSeekReasoningEffort, Path requestsDir, int keepFiles) {
        this.ollamaUrl = ollamaUrl;
        this.deepSeekUrl = deepSeekUrl;
        this.deepSeekKey = deepSeekKey;
        this.timeout = timeout;
        this.think = think;
        this.defaultContextLimit = defaultContextLimit;
        this.defaultNumCtx = defaultNumCtx;
        this.reasoningLevel = reasoningLevel;
        this.deepSeekReasoning = deepSeekReasoning;
        this.deepSeekReasoningEffort = deepSeekReasoningEffort;
        this.requestsDir = requestsDir;
        this.keepFiles = keepFiles;
    }

    /**
     * Создаёт порт провайдера. {@code numCtx} переопределяет и окно модели
     * (num_ctx), и видимый агенту лимит контекста; {@code keepAlive}
     * принимается для полноты API — сам параметр передаётся в запросах
     * через {@link ru.pyshkov.huginn.core.ProviderOptions}.
     */
    public ModelPort create(String provider, String model, Integer numCtx, String keepAlive) {
        return new RecordingModelPort(createDelegate(provider, model, numCtx, keepAlive),
                requestsDir, keepFiles);
    }

    /**
     * Порт провайдера без записи запросов: записью занимается внешний
     * {@link RecordingModelPort}-бин, который оборачивает делегата один раз.
     */
    public ModelPort createDelegate(String provider, String model, Integer numCtx,
                                    String keepAlive) {
        if ("deepseek".equalsIgnoreCase(provider)) {
            return new DeepSeekModelPort(deepSeekUrl, model,
                    DeepSeekKeyResolver.resolve(deepSeekKey), timeout, deepSeekEffort());
        }
        int effectiveNumCtx = numCtx != null ? numCtx : defaultNumCtx;
        int contextLimit = numCtx != null ? numCtx : defaultContextLimit;
        return new OllamaModelPort(ollamaUrl, model, timeout, think, contextLimit, effectiveNumCtx);
    }

    /** Уровень 1..5: 1–2 — low, 3 — medium, 4–5 — high. */
    private String deepSeekEffort() {
        if (deepSeekReasoningEffort != null && !deepSeekReasoningEffort.isBlank()) {
            return deepSeekReasoningEffort.strip();
        }
        return deepSeekReasoning ? reasoningEffort(reasoningLevel) : "low";
    }

    public int defaultNumCtx() {
        return defaultNumCtx;
    }

    public int defaultContextLimit() {
        return defaultContextLimit;
    }

    /** Уровень 1..5: 1–2 — low, 3 — medium, 4–5 — high. */
    private static String reasoningEffort(int level) {
        if (level <= 2) {
            return "low";
        }
        if (level == 3) {
            return "medium";
        }
        return "high";
    }
}
