package ru.pyshkov.huginn.core;

import java.math.BigDecimal;

public interface TokenCounter {
    Usage turnUsage(AgentSession session);
    Usage sessionUsage(AgentSession session);
    Double contextUsage(AgentSession session);
    BigDecimal cost(AgentSession session);
}
