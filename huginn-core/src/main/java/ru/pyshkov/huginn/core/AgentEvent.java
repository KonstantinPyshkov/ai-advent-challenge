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

    record TurnFinished(String content) implements AgentEvent {
    }

    record AgentError(String message) implements AgentEvent {
    }
}
