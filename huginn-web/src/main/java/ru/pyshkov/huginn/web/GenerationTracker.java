package ru.pyshkov.huginn.web;

import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Счётчик активных генераций: переключение модели запрещено, пока модель
 * занята ответом. Значение не уходит в минус даже при лишнем {@link #end()}.
 */
@Component
public class GenerationTracker {

    private final AtomicInteger active = new AtomicInteger();

    /** Начало генерации: увеличивает счётчик. */
    public void begin() {
        active.incrementAndGet();
    }

    /** Завершение генерации: уменьшает счётчик, но не ниже нуля. */
    public void end() {
        active.updateAndGet(value -> value > 0 ? value - 1 : 0);
    }

    /** Есть ли хотя бы одна активная генерация. */
    public boolean busy() {
        return active.get() > 0;
    }

    /** Количество активных генераций. */
    public int active() {
        return active.get();
    }
}
