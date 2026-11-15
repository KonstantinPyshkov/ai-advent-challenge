package ru.pyshkov.huginn.agent.runtime;

import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.ModelDescriptor;
import ru.pyshkov.huginn.core.Pricing;
import ru.pyshkov.huginn.core.Role;
import ru.pyshkov.huginn.core.TokenStats;
import ru.pyshkov.huginn.core.Usage;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class TokenStatsService {

    private TokenStatsService() {
    }

    public static TokenStats compute(AgentSession session, ModelDescriptor descriptor,
                                     BigDecimal usdRub) {
        int lastUser = -1;
        for (int i = 0; i < session.messages().size(); i++) {
            if (session.messages().get(i).role() == Role.USER) {
                lastUser = i;
            }
        }

        int history = 0;
        int request = 0;
        int response = 0;
        int context = 0;
        int lastCall = 0;
        BigDecimal requestCost = BigDecimal.ZERO;
        BigDecimal chatCost = BigDecimal.ZERO;
        boolean requestPriced = false;
        boolean chatPriced = false;

        for (int i = 0; i < session.messages().size(); i++) {
            AgentMessage message = session.messages().get(i);
            Usage usage = message.usage();
            if (usage == null) {
                continue;
            }
            int prompt = value(usage.promptTokens());
            int completion = value(usage.completionTokens());
            int total = value(usage.totalTokens());
            history += total;
            if (i > lastUser) {
                request += total;
            }
            response = completion;
            context = prompt;
            lastCall = total;

            BigDecimal cost = cost(usage, descriptor.pricing(), usdRub);
            if (cost != null) {
                chatCost = chatCost.add(cost);
                chatPriced = true;
                if (i > lastUser) {
                    requestCost = requestCost.add(cost);
                    requestPriced = true;
                }
            }
        }

        int limit = descriptor.contextLimit() == null ? 0 : descriptor.contextLimit();
        double percent = limit <= 0 ? 0 : Math.min(100.0, 100.0 * context / limit);
        return new TokenStats(
                request,
                lastCall,
                response,
                history,
                context,
                limit,
                Math.round(percent * 10.0) / 10.0,
                requestPriced ? money(requestCost) : null,
                chatPriced ? money(chatCost) : null
        );
    }

    private static BigDecimal cost(Usage usage, Pricing pricing, BigDecimal usdRub) {
        if (pricing == null || pricing.inputPerMillion() == null
                || pricing.outputPerMillion() == null) {
            return null;
        }
        BigDecimal million = BigDecimal.valueOf(1_000_000);
        BigDecimal input = BigDecimal.valueOf(value(usage.promptTokens()))
                .multiply(pricing.inputPerMillion()).divide(million, 12, RoundingMode.HALF_UP);
        BigDecimal output = BigDecimal.valueOf(value(usage.completionTokens()))
                .multiply(pricing.outputPerMillion()).divide(million, 12, RoundingMode.HALF_UP);
        return input.add(output).multiply(usdRub == null ? BigDecimal.ONE : usdRub);
    }

    private static BigDecimal money(BigDecimal value) {
        return value.setScale(6, RoundingMode.HALF_UP);
    }

    private static int value(Integer value) {
        return value == null ? 0 : value;
    }
}
