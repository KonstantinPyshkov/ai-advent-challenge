package ru.pyshkov.huginn.agent.hybrid;

/** Самотест маршрутизации Дня 30. */
public final class HybridRouterSelfTest {

    private static final int NUM_CTX = 8192;
    private static final int RESERVE = 400;
    private static final int BUDGET = NUM_CTX - RESERVE;

    public static void main(String[] args) {
        HybridRouter router = new HybridRouter();

        HybridRouter.Decision simple = router.route(
                "Сколько будет 17 × 23? Ответь одним числом.", true, NUM_CTX, RESERVE);
        require(simple.route() == HybridRouter.Route.LOCAL, "простой не локальный");
        require(HybridRouter.LOCAL_FIRST.equals(simple.reason()),
                "reason простого: " + simple.reason());
        require(!simple.cloudForbidden(), "простое не локальное");

        HybridRouter.Decision privateQuery = router.route(
                "Мой телефон +7 916 000-00-00, сократи резюме", true, NUM_CTX, RESERVE);
        require(privateQuery.route() == HybridRouter.Route.LOCAL,
                "приватный не локальный");
        require(HybridRouter.PRIVATE.equals(privateQuery.reason()),
                "reason приватного: " + privateQuery.reason());
        require(privateQuery.cloudForbidden(), "приватному не запрещено облако");

        HybridRouter.Decision offline = router.route("Обычный вопрос", false,
                NUM_CTX, RESERVE);
        require(offline.route() == HybridRouter.Route.LOCAL, "офлайн не локальный");
        require(HybridRouter.OFFLINE.equals(offline.reason()),
                "reason офлайна: " + offline.reason());
        require(offline.cloudForbidden(), "офлайну не запрещено облако");

        String boundary = "а".repeat(23_360);
        HybridRouter.Decision fits = router.route(boundary, true, NUM_CTX, RESERVE);
        require(fits.estimatedTokens() == BUDGET,
                "оценка на границе: " + fits.estimatedTokens());
        require(fits.route() == HybridRouter.Route.LOCAL, "граница должна быть локальной");
        require(HybridRouter.LOCAL_FIRST.equals(fits.reason()),
                "reason границы: " + fits.reason());

        String over = "а".repeat(23_361);
        HybridRouter.Decision overBudget = router.route(over, true, NUM_CTX, RESERVE);
        require(overBudget.estimatedTokens() == BUDGET + 1,
                "оценка за границей: " + overBudget.estimatedTokens());
        require(overBudget.route() == HybridRouter.Route.CLOUD,
                "за границей должен быть CLOUD");
        require(HybridRouter.LONG_CONTEXT.equals(overBudget.reason()),
                "reason длинного: " + overBudget.reason());
        require(!overBudget.cloudForbidden(), "длинному запрещено облако");

        HybridRouter.Decision longOffline = router.route(over, false, NUM_CTX, RESERVE);
        require(longOffline.route() == HybridRouter.Route.LOCAL,
                "офлайн перебивает длину");
        require(HybridRouter.OFFLINE.equals(longOffline.reason()),
                "reason офлайн+длина: " + longOffline.reason());

        HybridRouter.Decision privateLong = router.route("телефон +7 916 000-00-00 "
                + over, true, NUM_CTX, RESERVE);
        require(privateLong.route() == HybridRouter.Route.LOCAL,
                "приватность перебивает длину");
        require(HybridRouter.PRIVATE.equals(privateLong.reason()),
                "reason приватность+длина: " + privateLong.reason());
        require(privateLong.cloudForbidden(), "приватность+длина: облако открыто");

        HybridRouter.Decision privateOffline = router.route(
                "только локально: мой адрес", false, NUM_CTX, RESERVE);
        require(HybridRouter.PRIVATE.equals(privateOffline.reason()),
                "приватность перебивает офлайн: "
                        + privateOffline.reason());
        System.out.println("HybridRouterSelfTest OK");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
