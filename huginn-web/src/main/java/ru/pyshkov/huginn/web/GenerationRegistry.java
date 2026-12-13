package ru.pyshkov.huginn.web;

import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Один слот генерации: одновременно идёт не больше одного хода. Хранит
 * requestId, сессию, модель, накопленный текст, причину отмены и старт.
 *
 * <p>Слот занимается в контроллере до создания эмиттера: второй запрос
 * получает отказ 409 и модель не вызывает.</p>
 */
@Component
public final class GenerationRegistry {

    private final AtomicReference<Generation> active = new AtomicReference<>();

    /**
     * Занимает слот.
     *
     * @return новое поколение или {@code null}, если слот уже занят
     */
    public Generation begin(String requestId, String sessionId, String model) {
        Generation next = new Generation(requestId, sessionId, model);
        return active.compareAndSet(null, next) ? next : null;
    }

    /** Освобождает слот, если активен именно этот ход. */
    public void end(Generation generation) {
        active.compareAndSet(generation, null);
    }

    /** Есть ли активный ход. */
    public boolean busy() {
        return active.get() != null;
    }

    /** Активный ход, если он есть. */
    public Optional<Generation> active() {
        return Optional.ofNullable(active.get());
    }

    /**
     * Ставит кооперативный флаг отмены.
     *
     * @return {@code false}, если активного хода с такими id нет
     */
    public boolean cancel(String sessionId, String requestId, String reason) {
        Generation generation = active.get();
        if (generation == null
                || !generation.sessionId().equals(sessionId)
                || !generation.requestId().equals(requestId)) {
            return false;
        }
        generation.cancel(reason);
        return true;
    }

    /** Один активный ход: его состояние видно такту фаз и отмене. */
    public static final class Generation {

        private final String requestId;
        private final String sessionId;
        private final String model;
        private final long startedNanos = System.nanoTime();
        private final StringBuilder text = new StringBuilder();

        private volatile boolean generating;
        private volatile String cancelReason;
        private volatile String phase;
        private volatile long phaseStartedNanos = System.nanoTime();

        Generation(String requestId, String sessionId, String model) {
            this.requestId = requestId;
            this.sessionId = sessionId;
            this.model = model;
        }

        public String requestId() {
            return requestId;
        }

        public String sessionId() {
            return sessionId;
        }

        public String model() {
            return model;
        }

        /** Дописывает часть ответа модели. */
        public synchronized void append(String delta) {
            if (delta == null || delta.isEmpty()) {
                return;
            }
            generating = true;
            text.append(delta);
        }

        /** Накопленный текст ответа. */
        public synchronized String text() {
            return text.toString();
        }

        /** Пришла ли уже хоть одна часть ответа или рассуждения. */
        public boolean generating() {
            return generating;
        }

        /** Отмечает начало генерации по рассуждению. */
        public void markGenerating() {
            generating = true;
        }

        /** Время хода с начала, мс. */
        public long elapsedMs() {
            return (System.nanoTime() - startedNanos) / 1_000_000;
        }

        /** Время текущей фазы, мс. */
        public long phaseElapsedMs() {
            return (System.nanoTime() - phaseStartedNanos) / 1_000_000;
        }

        /** Текущая фаза: {@code LOADING}, {@code PROMPT} или {@code GENERATING}. */
        public String phase() {
            return phase;
        }

        /** Запоминает фазу и сбрасывает счётчик, если она изменилась. */
        public void phase(String next) {
            if (next != null && !next.equals(phase)) {
                phase = next;
                phaseStartedNanos = System.nanoTime();
            }
        }

        /** Кооперативная отмена: первая причина остаётся главной. */
        public void cancel(String reason) {
            if (cancelReason == null) {
                cancelReason = reason == null || reason.isBlank() ? "client" : reason;
            }
        }

        public boolean cancelled() {
            return cancelReason != null;
        }

        public String cancelReason() {
            return cancelReason;
        }
    }
}
