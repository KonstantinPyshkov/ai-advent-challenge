package ru.pyshkov.huginn.agent.hybrid;

import ru.pyshkov.huginn.agent.runtime.TokenEstimator;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.Role;

import java.time.Instant;
import java.util.List;

/**
 * Решение о маршруте запроса в гибридном режиме Дня 30.
 *
 * <p>Порядок проверок жёсткий и не зависит от промпта:</p>
 * <ol>
 *   <li>приватный запрос — только локально, облако запрещено даже после
 *       провала локальной проверки;</li>
 *   <li>облако недоступно (офлайн) — только локально;</li>
 *   <li>оценка контекста больше {@code numCtx - reserve} — сразу облако,
 *       локальной попытки нет;</li>
 *   <li>иначе локальный первый ход; после провала проверки — облако, если
 *       облако не запрещено и доступно.</li>
 * </ol>
 */
public final class HybridRouter {

    /** Маршрут хода. */
    public enum Route {
        LOCAL,
        CLOUD
    }

    /** Код причины решения. */
    public static final String PRIVATE = "PRIVATE";
    public static final String OFFLINE = "OFFLINE";
    public static final String LONG_CONTEXT = "LONG_CONTEXT";
    public static final String LOCAL_FIRST = "LOCAL_FIRST";

    /**
     * Решение по запросу.
     *
     * @param route          выбранный маршрут
     * @param reason         причина решения
     * @param cloudForbidden облако запрещено полностью
     * @param estimatedTokens оценка контекста запроса в токенах
     */
    public record Decision(Route route, String reason, boolean cloudForbidden,
                           int estimatedTokens) {
    }

    /**
     * Принимает решение по одному запросу.
     *
     * @param text          текст сообщения пользователя
     * @param cloudAvailable доступно ли облако
     * @param numCtx        окно локального контекста
     * @param reserve       запас окна под ответ и служебные сообщения
     * @return решение
     */
    public Decision route(String text, boolean cloudAvailable, int numCtx, int reserve) {
        int estimated = estimate(text);
        if (HybridPrivacy.isPrivate(text)) {
            return new Decision(Route.LOCAL, PRIVATE, true, estimated);
        }
        if (!cloudAvailable) {
            return new Decision(Route.LOCAL, OFFLINE, true, estimated);
        }
        int budget = Math.max(1, numCtx - Math.max(0, reserve));
        if (estimated > budget) {
            return new Decision(Route.CLOUD, LONG_CONTEXT, false, estimated);
        }
        return new Decision(Route.LOCAL, LOCAL_FIRST, false, estimated);
    }

    /** Оценка контекста тем же консервативным способом, что и агент. */
    public static int estimate(String text) {
        AgentMessage message = new AgentMessage("hybrid-estimate", Role.USER,
                text == null ? "" : text, List.of(), null, null, null, Instant.now());
        return TokenEstimator.estimate(List.of(message));
    }
}
