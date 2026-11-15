package ru.pyshkov.huginn.agent.runtime;

import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.ToolCall;

import java.util.List;

/** Conservative local estimate used to reject obviously oversized prompts. */
public final class TokenEstimator {

    private TokenEstimator() {
    }

    public static int estimate(List<AgentMessage> messages) {
        int chars = 0;
        for (AgentMessage message : messages) {
            chars += 16;
            if (message.content() != null) {
                chars += message.content().length();
            }
            for (ToolCall call : message.toolCalls()) {
                chars += call.name() == null ? 0 : call.name().length();
                chars += call.arguments() == null ? 0 : call.arguments().toString().length();
            }
        }
        return (int) Math.ceil(chars / 3.0);
    }
}
