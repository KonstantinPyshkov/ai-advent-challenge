package ru.pyshkov.huginn.core;

import java.util.List;

public record ChatCommand(
        List<AgentMessage> messages,
        List<ToolSpec> tools,
        double temperature,
        int maxTokens,
        boolean stream,
        List<String> stop,
        String purpose
) {
    public ChatCommand {
        messages = List.copyOf(messages);
        tools = tools == null ? List.of() : List.copyOf(tools);
        stop = stop == null ? List.of() : List.copyOf(stop);
        purpose = purpose == null ? "chat" : purpose;
    }
}
