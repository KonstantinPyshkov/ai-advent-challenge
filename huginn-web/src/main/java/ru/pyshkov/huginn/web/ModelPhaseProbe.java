package ru.pyshkov.huginn.web;

/**
 * Проверка, загружена ли локальная модель в память: фаза {@code LOADING}
 * показывается, пока модели нет в {@code GET /api/ps}.
 */
@FunctionalInterface
public interface ModelPhaseProbe {

    /** @return {@code true}, если модель уже в памяти Ollama */
    boolean loaded(String model);
}
