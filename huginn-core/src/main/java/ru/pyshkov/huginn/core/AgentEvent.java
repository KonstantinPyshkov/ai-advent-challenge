package ru.pyshkov.huginn.core;

public sealed interface AgentEvent permits
        AgentEvent.TurnStarted,
        AgentEvent.ModelDelta,
        AgentEvent.ReasoningDelta,
        AgentEvent.ToolCallRequested,
        AgentEvent.ToolResultReady,
        AgentEvent.UsageUpdated,
        AgentEvent.ContextWarning,
        AgentEvent.SummaryUpdated,
        AgentEvent.SummaryWarning,
        AgentEvent.FactsUpdated,
        AgentEvent.FactsWarning,
        AgentEvent.AuxiliaryUsage,
        AgentEvent.InvariantBlocked,
        AgentEvent.PipelineUpdated,
        AgentEvent.MemoryChanged,
        AgentEvent.TurnFinished,
        AgentEvent.AgentError {

    record TurnStarted(String sessionId) implements AgentEvent {
    }

    record ModelDelta(String text) implements AgentEvent {
    }

    record ReasoningDelta(String text) implements AgentEvent {
    }

    record ToolCallRequested(ToolCall call) implements AgentEvent {
    }

    record ToolResultReady(ToolResult result) implements AgentEvent {
    }

    record UsageUpdated(Usage usage) implements AgentEvent {
    }

    record ContextWarning(int estimatedTokens, int limit) implements AgentEvent {
    }

    record SummaryUpdated(int from, int through, int summaryTokens, String summary) implements AgentEvent {
    }

    record SummaryWarning(String message) implements AgentEvent {
    }

    record FactsUpdated(int count, java.util.Map<String, String> facts) implements AgentEvent {
    }

    record FactsWarning(String message) implements AgentEvent {
    }

    record AuxiliaryUsage(String purpose, Usage usage) implements AgentEvent {
    }

    /** Ответ заменён отказом: перечислены названия нарушенных инвариантов. */
    record InvariantBlocked(java.util.List<String> titles, int count) implements AgentEvent {
    }

    /** Цепочка шагов: старт, шаг, остановка или завершение. */
    record PipelineUpdated(PipelineState state) implements AgentEvent {
    }

    /** Факт памяти создан, заменён, добавлен или отклонён как устаревший. */
    record MemoryChanged(String key, String action, String oldValue, String newValue)
            implements AgentEvent {
    }

    record TurnFinished(String content) implements AgentEvent {
    }

    /**
     * Отказ модели или генерации.
     *
     * @param message человеческий текст, без stack trace
     * @param code    код отказа {@code ModelFailureCode} или {@code null},
     *                если отказ не от модели
     */
    record AgentError(String message, String code) implements AgentEvent {
        public AgentError(String message) {
            this(message, null);
        }
    }
}
