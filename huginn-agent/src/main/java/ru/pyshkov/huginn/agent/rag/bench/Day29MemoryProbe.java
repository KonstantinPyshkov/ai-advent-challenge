package ru.pyshkov.huginn.agent.rag.bench;

import ru.pyshkov.huginn.agent.model.ModelSwitchService;

import java.util.List;

/**
 * Замер RAM активной локальной модели по данным {@code ModelSwitchService}.
 *
 * <p>Отдельный HTTP-клиент не нужен: {@code /api/ps} уже читается сервисом
 * переключения. {@code ramBytes} — это {@code size_vram} (как
 * {@code active.ramBytes} в {@code /api/models}), {@code sizeBytes} — полный
 * размер модели с KV-кэшем.</p>
 */
public final class Day29MemoryProbe {

    private final Day29ModelSwitch models;

    public Day29MemoryProbe(Day29ModelSwitch models) {
        if (models == null) {
            throw new IllegalArgumentException("Сервис моделей обязателен");
        }
        this.models = models;
    }

    /**
     * Замер активной модели.
     *
     * @param model имя модели
     * @return замер; нули, если модель не загружена или Ollama недоступна
     */
    public Measurement measure(String model) {
        if (model == null || model.isBlank()) {
            return Measurement.NONE;
        }
        String target = model.strip();
        try {
            ModelSwitchService.LocalModel running = find(models.runningModels(), target);
            if (running != null) {
                return new Measurement(running.vramBytes(), running.sizeBytes(), true);
            }
            ModelSwitchService.LocalModel installed = find(models.listLocalModels(), target);
            if (installed != null) {
                return new Measurement(0L, installed.sizeBytes(), installed.loaded());
            }
        } catch (RuntimeException e) {
            // Метрика памяти не должна ронять уже полученный ответ.
            return Measurement.NONE;
        }
        return Measurement.NONE;
    }

    private static ModelSwitchService.LocalModel find(
            List<ModelSwitchService.LocalModel> models, String name) {
        if (models == null) {
            return null;
        }
        for (ModelSwitchService.LocalModel model : models) {
            if (model != null && name.equals(model.name())) {
                return model;
            }
        }
        return null;
    }

    /**
     * Замер памяти.
     *
     * @param ramBytes  занятая RAM ({@code size_vram})
     * @param sizeBytes полный размер модели
     * @param loaded    модель загружена
     */
    public record Measurement(long ramBytes, long sizeBytes, boolean loaded) {
        public static final Measurement NONE = new Measurement(0L, 0L, false);

        public Measurement {
            ramBytes = Math.max(0, ramBytes);
            sizeBytes = Math.max(0, sizeBytes);
        }
    }
}
