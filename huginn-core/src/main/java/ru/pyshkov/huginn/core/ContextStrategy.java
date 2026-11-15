package ru.pyshkov.huginn.core;

import java.util.List;

public interface ContextStrategy {
    List<AgentMessage> build(AgentSession session, String newUserMessage);
}
