package ru.pyshkov.huginn.agent.model;

import java.util.List;

/**
 * Предохранитель переключения модели: единые правила отказа без Spring.
 *
 * <p>Порядок проверок важен: занятость важнее режима, режим — важнее имени,
 * поэтому «занято + облачный режим» даёт 409, а не 400.</p>
 */
public final class ModelSwitchGuard {

    /** Решение по запросу переключения: статус ответа и текст ошибки. */
    public record Decision(int status, String error) {
        public boolean allowed() {
            return status == 200;
        }
    }

    /**
     * Проверяет, можно ли переключить модель.
     *
     * @param busy      модель сейчас отвечает на запрос
     * @param mode      режим провайдера: {@code API} или {@code LOCAL}
     * @param model     запрошенная модель; {@code null} или пустая — ошибка
     * @param available доступные для чата модели
     * @return 200 без ошибки либо 409/400 с текстом причины
     */
    public Decision check(boolean busy, String mode, String model, List<String> available) {
        if (busy) {
            return new Decision(409, "модель занята: дождитесь ответа");
        }
        if ("API".equals(mode)) {
            return new Decision(400, "в облачном режиме модель не переключается");
        }
        if (model == null || model.isBlank()
                || available == null || !available.contains(model)) {
            return new Decision(400, "неизвестная модель: " + model);
        }
        return new Decision(200, null);
    }

    /**
     * Отображает ошибку переключения в решение для ответа: некорректный
     * запрос — 400, недоступность модели или провайдера — 503.
     *
     * @param error ошибка переключения
     * @return 400 для {@link IllegalArgumentException}, иначе 503, с текстом
     */
    public static Decision fromFailure(RuntimeException error) {
        String text = error == null ? null : error.getMessage();
        boolean blank = text == null || text.isBlank();
        if (error instanceof IllegalArgumentException) {
            return new Decision(400, blank ? "некорректный запрос" : text);
        }
        return new Decision(503, blank ? "модель недоступна" : text);
    }
}
