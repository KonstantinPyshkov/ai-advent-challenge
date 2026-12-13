package ru.pyshkov.huginn.agent.rag.bench;

import ru.pyshkov.huginn.agent.model.ModelSwitchService;

import java.util.List;

/**
 * Узкий порт переключения и состояния локальных моделей Ollama для Дня 29.
 *
 * <p>Позволяет сервису прогона не зависеть от {@link ModelSwitchService}
 * напрямую и подменять его в самотестах. В приложении реализуется адаптером
 * над Spring-бином {@code ModelSwitchService}.</p>
 */
public interface Day29ModelSwitch {

    /** Модели из {@code /api/tags} с признаком загрузки. */
    List<ModelSwitchService.LocalModel> listLocalModels();

    /** Загруженные модели из {@code /api/ps}. */
    List<ModelSwitchService.LocalModel> runningModels();

    /** Переключает модель и окно, выгружая чужие модели. */
    ModelSwitchService.SwitchResult switchTo(String model, Integer numCtx, String keepAlive);

    /** Текущая модель или {@code null}. */
    String currentModel();

    /** Текущее окно контекста. */
    int currentNumCtx();

    /** Текущий {@code keep_alive}. */
    String currentKeepAlive();
}
