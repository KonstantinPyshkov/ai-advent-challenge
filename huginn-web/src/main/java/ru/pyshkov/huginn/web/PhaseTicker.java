package ru.pyshkov.huginn.web;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Такт фаз жизненного цикла хода: раз в {@link #TICK_MS} пишет событие
 * {@code phase} в поток событий. Эта же запись — пинг, по которому
 * обнаруживается закрытая вкладка: ошибка записи ставит отмену с причиной
 * {@code client}.
 */
public final class PhaseTicker implements AutoCloseable {

    /** Период такта: событие не чаще ~700 мс. */
    public static final long TICK_MS = 700L;

    /** Фаза загрузки модели в память. */
    public static final String LOADING = "LOADING";
    /** Фаза обработки промпта. */
    public static final String PROMPT = "PROMPT";
    /** Фаза генерации ответа. */
    public static final String GENERATING = "GENERATING";

    private static final String PROVIDER_OLLAMA = "ollama";

    private final EventSink sink;
    private final GenerationRegistry.Generation generation;
    private final ModelPhaseProbe probe;
    private final ScheduledExecutorService scheduler;
    private final long tickMs;
    private final String provider;

    private volatile ScheduledFuture<?> task;
    private volatile boolean started;
    /** Была ли модель в /api/ps в момент старта хода; проба берётся один раз. */
    private volatile Boolean loadedAtStart;

    public PhaseTicker(EventSink sink, GenerationRegistry.Generation generation,
                       ModelPhaseProbe probe, ScheduledExecutorService scheduler,
                       String provider, long tickMs) {
        this.sink = sink;
        this.generation = generation;
        this.probe = probe;
        this.scheduler = scheduler;
        this.provider = provider == null ? PROVIDER_OLLAMA : provider;
        this.tickMs = tickMs <= 0 ? TICK_MS : tickMs;
    }

    /** Первое событие отправляется сразу, дальше — по такту. */
    public synchronized void start() {
        if (started) {
            return;
        }
        // Состояние /api/ps запоминаем до вызова модели: Ollama показывает
        // модель в списке уже во время загрузки, поэтому повторная проба
        // «загружена» не означает «готова».
        loadedAtStart = probeLoaded();
        started = true;
        tick();
        if (!started) {
            // Первая запись уже обнаружила закрытую вкладку.
            return;
        }
        task = scheduler.scheduleAtFixedRate(this::tickQuietly, tickMs, tickMs,
                TimeUnit.MILLISECONDS);
    }

    private void tickQuietly() {
        try {
            tick();
        } catch (RuntimeException e) {
            // Такт не смог записать событие: клиента считаем ушедшим.
            generation.cancel("client");
            close();
        }
    }

    private synchronized void tick() {
        if (!started) {
            return;
        }
        if (generation.cancelled()) {
            close();
            return;
        }
        generation.phase(computePhase());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("phase", generation.phase());
        payload.put("elapsedMs", generation.elapsedMs());
        payload.put("phaseElapsedMs", generation.phaseElapsedMs());
        payload.put("model", generation.model());
        try {
            sink.send("phase", payload);
        } catch (IOException | RuntimeException e) {
            // Любая ошибка записи значит, что клиент закрыл вкладку.
            generation.cancel("client");
            close();
        }
    }

    /**
     * Первый токен: фаза {@code GENERATING} отправляется сразу, не дожидаясь
     * такта. Иначе при быстрой генерации её можно не увидеть вовсе.
     */
    public synchronized void tokenSeen() {
        if (!started || generation.cancelled()) {
            return;
        }
        if (generation.generating() && GENERATING.equals(generation.phase())) {
            return;
        }
        try {
            tick();
        } catch (RuntimeException e) {
            close();
        }
    }

    private String computePhase() {
        if (generation.generating()) {
            return GENERATING;
        }
        if (!PROVIDER_OLLAMA.equalsIgnoreCase(provider)) {
            // Облачная модель не грузится в память: сразу обработка промпта.
            return PROMPT;
        }
        Boolean loaded = loadedAtStart;
        if (loaded == null) {
            // Такт до старта: решение всё равно принимаем один раз.
            loaded = probeLoaded();
            loadedAtStart = loaded;
        }
        // Модели не было в памяти на старте — держим LOADING до первого токена
        // и не показываем промежуточный PROMPT.
        return loaded ? PROMPT : LOADING;
    }

    private boolean probeLoaded() {
        return probe == null || probe.loaded(generation.model());
    }

    @Override
    public synchronized void close() {
        started = false;
        ScheduledFuture<?> current = task;
        task = null;
        if (current != null) {
            current.cancel(false);
        }
    }
}
