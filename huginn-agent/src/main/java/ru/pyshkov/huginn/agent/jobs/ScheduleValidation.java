package ru.pyshkov.huginn.agent.jobs;

/** Проверка полей задачи. Сообщения — для ответа 400, по-русски. */
public final class ScheduleValidation {

    private ScheduleValidation() {
    }

    public static ScheduleRequest request(ScheduleRequest request, ScheduleConfig config) {
        if (request == null) {
            throw new ScheduleException("Тело запроса пустое");
        }
        String title = request.title() == null || request.title().isBlank()
                ? "ETH/USD" : request.title().strip();
        if (title.length() > 120) {
            throw new ScheduleException("Название задачи длиннее 120 символов");
        }
        String pair = pair(request.pair() == null || request.pair().isBlank()
                ? config.defaultPair() : request.pair());
        int collect = request.collectIntervalSeconds() <= 0
                ? config.defaultCollectSeconds() : request.collectIntervalSeconds();
        int summary = request.summaryIntervalSeconds() <= 0
                ? config.defaultSummarySeconds() : request.summaryIntervalSeconds();
        if (collect < config.minCollectSeconds()) {
            throw new ScheduleException("Интервал сбора не меньше "
                    + config.minCollectSeconds() + " секунд");
        }
        if (summary < collect) {
            throw new ScheduleException("Интервал сводки не меньше интервала сбора");
        }
        if (collect > 86_400 || summary > 604_800) {
            throw new ScheduleException("Интервал слишком большой");
        }
        return new ScheduleRequest(title, pair, collect, summary);
    }

    public static String pair(String value) {
        if (value == null || value.isBlank()) {
            throw new ScheduleException("Пара не задана");
        }
        String canonical = value.toUpperCase()
                .replace("-", "")
                .replace("/", "")
                .replace("_", "")
                .strip();
        if (!canonical.matches("[A-Z0-9]{5,20}")) {
            throw new ScheduleException("Некорректная пара: " + value);
        }
        return canonical;
    }

    /** ETHUSD → ETH/USD только для отображения. */
    public static String label(String pair) {
        if (pair == null || pair.length() < 6) {
            return pair == null ? "" : pair;
        }
        return pair.substring(0, 3) + "/" + pair.substring(3);
    }
}
