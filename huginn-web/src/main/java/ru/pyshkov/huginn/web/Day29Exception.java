package ru.pyshkov.huginn.web;

/**
 * Ошибка режима оптимизации локальной LLM (День 29).
 *
 * <p>Код уходит в SSE-событие {@code agent_error}: {@code DAY29_SEQUENCE} —
 * нарушен порядок вопросов, {@code DAY29_FAILED} — сбой модели, сети или
 * поиска. {@link #conflict()} соответствует HTTP 409 для start/stop.</p>
 */
public final class Day29Exception extends RuntimeException {

    public static final String CODE_SEQUENCE = "DAY29_SEQUENCE";
    public static final String CODE_FAILED = "DAY29_FAILED";

    private final String code;
    private final boolean conflict;

    public Day29Exception(String message) {
        this(message, CODE_FAILED, false, null);
    }

    public Day29Exception(String message, String code) {
        this(message, code, false, null);
    }

    public Day29Exception(String message, String code, boolean conflict) {
        this(message, code, conflict, null);
    }

    public Day29Exception(String message, String code, boolean conflict, Throwable cause) {
        super(message, cause);
        this.code = code == null || code.isBlank() ? CODE_FAILED : code;
        this.conflict = conflict;
    }

    /** Код для {@code agent_error}. */
    public String code() {
        return code;
    }

    /** Ошибка состояния: прогон уже идёт или активного прогона нет. */
    public boolean conflict() {
        return conflict;
    }

    /** Нарушен порядок вопросов или чужая сессия. */
    public static Day29Exception sequence(String message) {
        return new Day29Exception(message, CODE_SEQUENCE);
    }

    /** Сбой варианта или прогона. */
    public static Day29Exception failed(String message, Throwable cause) {
        return new Day29Exception(message, CODE_FAILED, false, cause);
    }

    /** Конфликт состояния для HTTP 409. */
    public static Day29Exception conflict(String message) {
        return new Day29Exception(message, CODE_FAILED, true);
    }
}
