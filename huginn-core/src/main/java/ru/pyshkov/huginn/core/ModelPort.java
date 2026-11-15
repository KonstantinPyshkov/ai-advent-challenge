package ru.pyshkov.huginn.core;

import java.util.function.Consumer;

public interface ModelPort {
    ModelDescriptor descriptor();

    ChatResult chat(ChatCommand command);

    default ChatResult chat(ChatCommand command, Consumer<AgentEvent> events) {
        return chat(command);
    }
}
