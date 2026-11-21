package ru.pyshkov.huginn.agent.runtime;

import ru.pyshkov.huginn.agent.store.InMemoryTaskStore;
import ru.pyshkov.huginn.core.TaskStage;
import ru.pyshkov.huginn.core.TaskState;
import ru.pyshkov.huginn.core.TaskStore;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Конечный автомат задачи. Все переходы проверяются здесь, до сохранения
 * состояния. Содержимое этапов (анкета, план, результат) приходит из чата
 * через отдельные инструменты, а подтверждение перехода — из чата или
 * кнопкой в правой панели.
 */
public final class TaskService {

    public static final String GOAL = "goal";
    public static final String CONTEXT = "context";
    public static final String CONSTRAINTS = "constraints";
    public static final String DONE_CRITERIA = "doneCriteria";
    public static final String PLAN = "plan";
    public static final String RESULT = "result";

    private static final List<String> SURVEY_FIELDS =
            List.of(GOAL, CONTEXT, CONSTRAINTS, DONE_CRITERIA);

    private final TaskStore store;
    private final TaskLifecycleListener listener;

    public TaskService() {
        this(new InMemoryTaskStore(), TaskLifecycleListener.NONE);
    }

    public TaskService(TaskStore store) {
        this(store, TaskLifecycleListener.NONE);
    }

    public TaskService(TaskStore store, TaskLifecycleListener listener) {
        this.store = store;
        this.listener = listener == null ? TaskLifecycleListener.NONE : listener;
    }

    public synchronized boolean isEnabled(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return false;
        }
        return store.find(sessionId).map(TaskState::enabled).orElse(false);
    }

    public synchronized TaskState setEnabled(String sessionId, boolean enabled) {
        TaskState current = get(sessionId);
        if (enabled && current.stage() == TaskStage.DONE) {
            current = save(initial(sessionId));
        }
        if (current.enabled() == enabled) {
            return current;
        }
        TaskState saved = save(update(current, current.stage(), current.step(),
                current.expectedAction(), current.note(), current.paused(), enabled,
                current.validationPassed(), current.validationMessage(), current.data()));
        if (enabled) {
            listener.started(sessionId);
        }
        return saved;
    }

    public synchronized TaskState get(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new TaskRejectedException("Не указан sessionId");
        }
        return store.find(sessionId).orElseGet(() -> save(initial(sessionId)));
    }

    /**
     * Сохраняет ответы анкеты, пришедшие из чата. Можно передавать как все
     * четыре поля сразу, так и по одному: заполненные значения дополняются.
     */
    public synchronized TaskState mergeSurvey(String sessionId, Map<String, String> answers) {
        TaskState current = get(sessionId);
        requireStage(current, TaskStage.INTAKE, "Анкета заполняется только на этапе INTAKE");
        requireActive(current);
        if (answers == null || answers.isEmpty()) {
            throw new TaskRejectedException("Нет ответов анкеты");
        }
        Map<String, String> data = new LinkedHashMap<>(current.data());
        int updated = 0;
        for (String field : SURVEY_FIELDS) {
            String value = clean(answers.get(field));
            if (!value.isEmpty()) {
                data.put(field, value);
                updated++;
            }
        }
        if (updated == 0) {
            throw new TaskRejectedException(
                    "Не указано ни одно поле анкеты: цель, контекст, ограничения, критерии готовности");
        }
        boolean complete = missingSurvey(data).isEmpty();
        TaskState next = update(current, current.stage(), stepFor(current.stage()),
                complete ? "Проверить данные и подтвердить переход"
                        : "Ответить на оставшиеся вопросы анкеты",
                complete ? "Анкета заполнена" : "Анкета обновлена",
                false, current.enabled(), false, "", data);
        return save(next);
    }

    /**
     * Сохраняет план, который пользователь сформулировал в чате.
     */
    public synchronized TaskState savePlan(String sessionId, String plan) {
        TaskState current = get(sessionId);
        requireStage(current, TaskStage.PLANNING, "План сохраняется на этапе PLANNING");
        requireActive(current);
        String value = clean(plan);
        if (value.isEmpty()) {
            throw new TaskRejectedException("План не может быть пустым");
        }
        Map<String, String> data = new LinkedHashMap<>(current.data());
        data.put(PLAN, value);
        TaskState next = update(current, TaskStage.PLANNING, stepFor(TaskStage.PLANNING),
                "Подтвердить переход в EXECUTION", "План сохранён",
                false, current.enabled(), false, "", data);
        return save(next);
    }

    /**
     * Сохраняет результат выполнения. На этапе VALIDATION повторно запускает
     * проверку, чтобы результат можно было исправить и перепроверить.
     */
    public synchronized TaskState saveResult(String sessionId, String result) {
        TaskState current = get(sessionId);
        if (current.stage() != TaskStage.EXECUTION
                && current.stage() != TaskStage.VALIDATION) {
            throw new TaskRejectedException(
                    "Результат сохраняется на этапах EXECUTION и VALIDATION");
        }
        requireActive(current);
        String value = clean(result);
        if (value.isEmpty()) {
            throw new TaskRejectedException("Результат не может быть пустым");
        }
        Map<String, String> data = new LinkedHashMap<>(current.data());
        data.put(RESULT, value);

        boolean passed = false;
        String message = "Результат сохранён. Подтвердите переход в VALIDATION";
        String expected = "Подтвердить переход в VALIDATION";
        if (current.stage() == TaskStage.VALIDATION) {
            Validation validation = validate(data);
            passed = validation.passed();
            message = validation.message();
            expected = passed
                    ? "Подтвердить завершение"
                    : "Исправить результат и перепроверить";
        }
        TaskState next = update(current, current.stage(), stepFor(current.stage()),
                expected, "Результат сохранён",
                false, current.enabled(), passed, message, data);
        return save(next);
    }

    public synchronized TaskState transition(String sessionId, TaskStage target) {
        return transition(sessionId, target, false);
    }

    /**
     * Переход на следующий этап. Подтверждение обязательно только для DONE,
     * но и для остальных этапов сервер проверяет наличие данных этапа.
     */
    public synchronized TaskState transition(String sessionId, TaskStage target,
                                             boolean confirmed) {
        TaskState current = get(sessionId);
        if (target == null) {
            throw new TaskRejectedException("Не указан целевой этап");
        }
        if (current.paused()) {
            throw new TaskRejectedException(
                    "Задача на паузе: сначала продолжите её, затем переходите дальше");
        }
        if (!current.stage().canMoveTo(target)) {
            throw new TaskRejectedException("Недопустимый переход: " + current.stage()
                    + " → " + target + ". Разрешён только " + current.stage().next());
        }

        Map<String, String> data = new LinkedHashMap<>(current.data());
        boolean passed = current.validationPassed();
        String message = current.validationMessage();
        String note;
        String expected = actionFor(target);

        switch (target) {
            case PLANNING -> {
                ensureSurveyComplete(data);
                passed = false;
                message = "";
                note = "Анкета заполнена: 4 из 4";
            }
            case EXECUTION -> {
                String plan = clean(data.get(PLAN));
                if (plan.isEmpty()) {
                    throw new TaskRejectedException(
                            "Реализация запрещена: сначала сохраните план в чате");
                }
                passed = false;
                message = "";
                note = plan;
            }
            case VALIDATION -> {
                String result = clean(data.get(RESULT));
                if (result.isEmpty()) {
                    throw new TaskRejectedException(
                            "Сначала сохраните результат выполнения в чате");
                }
                Validation validation = validate(data);
                passed = validation.passed();
                message = validation.message();
                expected = passed
                        ? "Подтвердить завершение"
                        : "Исправить результат и перепроверить";
                note = result;
            }
            case DONE -> {
                if (!current.validationPassed()) {
                    throw new TaskRejectedException(
                            "Завершение запрещено: проверка не пройдена. "
                                    + (current.validationMessage().isBlank()
                                    ? "Сначала выполните проверку."
                                    : current.validationMessage()));
                }
                if (!confirmed) {
                    throw new TaskRejectedException(
                            "Завершение требует подтверждения пользователя в чате");
                }
                note = "Пользователь подтвердил завершение";
            }
            default -> throw new TaskRejectedException("Неизвестный целевой этап");
        }

        TaskState next = update(current, target, stepFor(target), expected,
                note, false, current.enabled(), passed, message, data);
        TaskState saved = save(next);
        if (target == TaskStage.DONE) {
            listener.completed(sessionId);
        }
        return saved;
    }

    /**
     * Переход по инициативе чата. Сервер проверяет, что последнее сообщение
     * пользователя содержит явную просьбу или подтверждение перехода.
     * Это не даёт модели перевести задачу самостоятельно после заполнения данных.
     */
    public synchronized TaskState transitionFromChat(String sessionId, TaskStage target,
                                                     boolean confirmed, String lastUserMessage) {
        if (!hasTransitionConfirmation(lastUserMessage)) {
            throw new TaskRejectedException(
                    "Переход требует явной просьбы или подтверждения пользователя в чате");
        }
        return transition(sessionId, target, confirmed);
    }

    private static final Pattern EXPLICIT_DA =
            Pattern.compile("(^|\\s)да([\\s,.!?]|$)", Pattern.CASE_INSENSITIVE);

    private static boolean hasTransitionConfirmation(String text) {
        String value = clean(text).toLowerCase(Locale.ROOT);
        if (value.isEmpty()) {
            return false;
        }
        return value.contains("подтвержд")
                || value.contains("перейд")
                || value.contains("переход")
                || value.contains("перейти")
                || value.contains("запускай")
                || value.contains("начинай")
                || value.contains("продолжай")
                || EXPLICIT_DA.matcher(value).find();
    }

    /**
     * Подтверждение перехода кнопкой в правой панели. Данные этапа уже
     * сохранены из чата; для DONE нажатие кнопки считается подтверждением.
     */
    public synchronized TaskState confirmNext(String sessionId) {
        TaskState current = get(sessionId);
        TaskStage target = current.stage().next();
        if (target == null) {
            throw new TaskRejectedException("Задача уже завершена");
        }
        return transition(sessionId, target, true);
    }

    public synchronized TaskState pause(String sessionId) {
        TaskState current = get(sessionId);
        if (current.paused()) {
            return current;
        }
        return save(update(current, current.stage(), current.step(),
                current.expectedAction(), current.note(), true, current.enabled(),
                current.validationPassed(), current.validationMessage(), current.data()));
    }

    public synchronized TaskState resume(String sessionId) {
        TaskState current = get(sessionId);
        if (!current.paused()) {
            return current;
        }
        return save(update(current, current.stage(), current.step(),
                current.expectedAction(), current.note(), false, current.enabled(),
                current.validationPassed(), current.validationMessage(), current.data()));
    }

    /**
     * Блок состояния для системного промпта. Содержит уже собранные данные,
     * чтобы после паузы не задавать те же вопросы повторно.
     */
    public synchronized String block(String sessionId) {
        TaskState state = get(sessionId);
        StringBuilder text = new StringBuilder("Состояние задачи (проверяется кодом):\n");
        text.append("- этап: ").append(state.stage()).append('\n');
        text.append("- шаг: ").append(state.step()).append('\n');
        text.append("- ожидаемое действие: ").append(state.expectedAction()).append('\n');
        TaskStage next = state.stage().next();
        text.append("- разрешённый следующий этап: ")
                .append(next == null ? "нет, задача завершена" : next.name()).append('\n');

        text.append("Анкета:\n");
        for (String field : SURVEY_FIELDS) {
            String value = clean(state.data().get(field));
            text.append("- ").append(label(field)).append(": ")
                    .append(value.isEmpty() ? "не заполнено" : value).append('\n');
        }
        String plan = clean(state.data().get(PLAN));
        text.append("- план: ").append(plan.isEmpty() ? "не сохранён" : plan).append('\n');
        String result = clean(state.data().get(RESULT));
        text.append("- результат: ").append(result.isEmpty() ? "не сохранён" : result)
                .append('\n');
        if (!state.validationMessage().isBlank()) {
            text.append("- проверка: ")
                    .append(state.validationPassed() ? "ПРОЙДЕНА" : "НЕ ПРОЙДЕНА")
                    .append(" — ").append(state.validationMessage()).append('\n');
        }
        if (state.paused()) {
            text.append("- задача на паузе: переходы запрещены до продолжения\n");
        }
        text.append("Правила: ответы анкеты сохраняй через task_survey, план — через "
                + "task_plan, результат — через task_result, паузу — через task_pause. "
                + "Переход выполняй через task_transition только после явной просьбы "
                + "пользователя. Если пользователь на этапе VALIDATION говорит "
                + "«подтверждаю завершение», «да, подтверждаю» или «переходи в DONE, "
                + "я подтверждаю», сразу вызывай task_transition с target=DONE и "
                + "confirm=true. Если проверка на VALIDATION пройдена "
                + "(validationPassed=true), не требуй дополнительных проверок: для "
                + "завершения достаточно явного подтверждения и task_transition с "
                + "target=DONE, confirm=true. Не выдумывай ответы и не перескакивай этапы.");
        return text.toString();
    }

    private static void ensureSurveyComplete(Map<String, String> data) {
        List<String> missing = missingSurvey(data);
        if (!missing.isEmpty()) {
            throw new TaskRejectedException("Анкета не заполнена. Нужны ответы: "
                    + String.join(", ", missing));
        }
    }

    private static Validation validate(Map<String, String> data) {
        List<String> missing = missingSurvey(data);
        if (!missing.isEmpty()) {
            return new Validation(false,
                    "Анкета не заполнена: " + String.join(", ", missing));
        }
        if (clean(data.get(RESULT)).isEmpty()) {
            return new Validation(false, "Результат выполнения не сохранён");
        }
        return new Validation(true,
                "Проверка пройдена: анкета заполнена 4 из 4, результат зафиксирован. "
                        + "Можно подтвердить завершение.");
    }

    private static List<String> missingSurvey(Map<String, String> data) {
        List<String> missing = new ArrayList<>();
        for (String field : SURVEY_FIELDS) {
            if (clean(data.get(field)).isEmpty()) {
                missing.add(label(field));
            }
        }
        return missing;
    }

    private static String label(String field) {
        return switch (field) {
            case GOAL -> "цель";
            case CONTEXT -> "контекст";
            case CONSTRAINTS -> "ограничения";
            case DONE_CRITERIA -> "критерии готовности";
            case PLAN -> "план";
            case RESULT -> "результат";
            default -> field;
        };
    }

    private static String stepFor(TaskStage stage) {
        return switch (stage) {
            case INTAKE -> "Заполнить анкету";
            case PLANNING -> "Согласовать план";
            case EXECUTION -> "Выполнить план";
            case VALIDATION -> "Проверить результат";
            case DONE -> "Задача завершена";
        };
    }

    private static String actionFor(TaskStage stage) {
        return switch (stage) {
            case INTAKE -> "Ответить на 4 вопроса анкеты";
            case PLANNING -> "Утвердить план";
            case EXECUTION -> "Начать реализацию";
            case VALIDATION -> "Запустить проверки";
            case DONE -> "Действий не требуется";
        };
    }

    private static void requireStage(TaskState state, TaskStage stage, String message) {
        if (state.stage() != stage) {
            throw new TaskRejectedException(message);
        }
    }

    private static void requireActive(TaskState state) {
        if (state.paused()) {
            throw new TaskRejectedException("Задача на паузе");
        }
    }

    private static String clean(String value) {
        return value == null ? "" : value.strip();
    }

    private static TaskState initial(String sessionId) {
        Instant now = Instant.now();
        return new TaskState(sessionId, TaskStage.INTAKE, stepFor(TaskStage.INTAKE),
                actionFor(TaskStage.INTAKE), "", false, false, false, "",
                Map.of(), now, now);
    }

    private TaskState save(TaskState state) {
        return store.save(state);
    }

    private static TaskState update(TaskState state, TaskStage stage, String step,
                                    String expectedAction, String note, boolean paused,
                                    boolean enabled, boolean validationPassed,
                                    String validationMessage, Map<String, String> data) {
        return new TaskState(state.sessionId(), stage, step, expectedAction, note,
                paused, enabled, validationPassed, validationMessage, data,
                state.createdAt(), Instant.now());
    }

    private record Validation(boolean passed, String message) {
    }
}
