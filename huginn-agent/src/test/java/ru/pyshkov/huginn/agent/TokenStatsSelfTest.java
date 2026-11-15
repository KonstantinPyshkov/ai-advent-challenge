package ru.pyshkov.huginn.agent;

import ru.pyshkov.huginn.agent.runtime.TokenStatsService;
import ru.pyshkov.huginn.core.AgentLimits;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.Mode;
import ru.pyshkov.huginn.core.ModelCapabilities;
import ru.pyshkov.huginn.core.ModelDescriptor;
import ru.pyshkov.huginn.core.Pricing;
import ru.pyshkov.huginn.core.Role;
import ru.pyshkov.huginn.core.TokenStats;
import ru.pyshkov.huginn.core.Usage;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

public final class TokenStatsSelfTest {

    public static void main(String[] args) {
        Instant now = Instant.now();
        AgentSession session = new AgentSession(
                "s", "test", Mode.LOCAL, "fake", "full",
                List.of(
                        new AgentMessage("u", Role.USER, "q", List.of(), null, null, null, now),
                        new AgentMessage("a", Role.ASSISTANT, "a", List.of(), null, null,
                                new Usage(100, 20, null, 10L), now)
                ),
                Map.of(), null, 0, AgentLimits.defaults(), now, now
        );
        ModelDescriptor priced = new ModelDescriptor(
                "fake", "test", "fake", Mode.API,
                new ModelCapabilities(true, true, true, true, true, false),
                8192, new Pricing(new BigDecimal("1"), new BigDecimal("1"), "USD")
        );
        TokenStats stats = TokenStatsService.compute(
                session, priced, new BigDecimal("82.14"));
        require(stats.requestTokens() == 120, "request");
        require(stats.responseTokens() == 20, "response");
        require(stats.historyTokens() == 120, "history");
        require(stats.contextTokens() == 100, "context");
        require(stats.requestCostRub() != null, "request cost");
        require(stats.chatCostRub() != null, "chat cost");
        System.out.println("TokenStatsSelfTest OK");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
