package ru.pyshkov.huginn.agent.hybrid;

/**
 * Итог одного хода гибридного режима.
 *
 * @param queryId          id запроса
 * @param category         категория запроса
 * @param expectedRoute    ожидаемый маршрут из конфига
 * @param route            фактический маршрут: {@code LOCAL} или {@code CLOUD}
 * @param reason           причина: {@code PRIVATE}, {@code OFFLINE},
 *                         {@code LONG_CONTEXT}, {@code LOCAL_FIRST} или код
 *                         провала локальной проверки при переходе в облако
 * @param localAttempt     был ли локальный вызов
 * @param localValid       прошёл ли локальный ответ проверку
 * @param validationCode   код проверки локального ответа
 * @param answer           ответ, который увидел пользователь
 * @param latencyMs        длительность хода
 * @param promptTokens     токены запроса фактического маршрута
 * @param completionTokens токены ответа фактического маршрута
 * @param costRub          фактическая стоимость хода в рублях
 * @param allCloudRub      стоимость, если бы весь ход ушёл в облако
 * @param localPromptChars знаков в локальном промпте
 * @param localPromptTokens оценка токенов локального промпта
 * @param localAnswerTokens оценка токенов локального ответа
 * @param cloudAvailable   было ли облако доступно на момент хода
 * @param error            ошибка облака, если локальный ответ оставлен
 */
public record HybridOutcome(
        String queryId,
        String category,
        String expectedRoute,
        String route,
        String reason,
        boolean localAttempt,
        boolean localValid,
        String validationCode,
        String answer,
        long latencyMs,
        int promptTokens,
        int completionTokens,
        double costRub,
        double allCloudRub,
        int localPromptChars,
        int localPromptTokens,
        int localAnswerTokens,
        boolean cloudAvailable,
        String error
) {

    public static final String LOCAL = "LOCAL";
    public static final String CLOUD = "CLOUD";

    public HybridOutcome {
        queryId = queryId == null ? "" : queryId;
        category = category == null ? "" : category;
        expectedRoute = expectedRoute == null ? "" : expectedRoute;
        route = route == null || route.isBlank() ? LOCAL : route;
        reason = reason == null ? "" : reason;
        validationCode = validationCode == null || validationCode.isBlank()
                ? HybridValidator.OK : validationCode;
        answer = answer == null ? "" : answer;
        latencyMs = Math.max(0, latencyMs);
        promptTokens = Math.max(0, promptTokens);
        completionTokens = Math.max(0, completionTokens);
        costRub = Math.max(0.0, costRub);
        allCloudRub = Math.max(0.0, allCloudRub);
        localPromptChars = Math.max(0, localPromptChars);
        localPromptTokens = Math.max(0, localPromptTokens);
        localAnswerTokens = Math.max(0, localAnswerTokens);
        error = error == null || error.isBlank() ? null : error;
    }

    /** Длина ответа в знаках. */
    public int answerChars() {
        return answer.length();
    }

    /**
     * Ход полностью локальный: данные не покинули устройство.
     *
     * <p>Признак — маршрут {@code LOCAL}, нулевая стоимость и отсутствие ошибки
     * облака. Провал локальной проверки не отменяет локальность: ответ остался
     * на устройстве. Ход, в котором облако пытались вызвать, но оно не
     * ответило ({@code error != null}), полностью локальным не считается.</p>
     */
    public boolean fullyLocal() {
        return LOCAL.equals(route) && costRub == 0.0 && error == null;
    }
}
