package ru.pyshkov.huginn.agent.hybrid;

import ru.pyshkov.huginn.agent.model.DeepSeekKeyResolver;
import ru.pyshkov.huginn.agent.model.DeepSeekModelPort;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.ModelDescriptor;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.Pricing;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;

/**
 * Серверный шлюз к облаку DeepSeek.
 *
 * <p>Браузер общается только с нашим сервером: ключ живёт здесь и никогда не
 * сериализуется, не логируется и не попадает в текст ошибок. Доступность
 * проверяется пробой {@code GET base/models}, результат кэшируется. При
 * {@code offlineSimulated=true} и проба, и вызов идут на заведомо недоступный
 * {@code offlineUrl}, поэтому офлайн-проверка не зависит от сети и не тратит
 * облачные токены.</p>
 */
public class CloudGateway implements ModelPort {

    private final String baseUrl;
    private final String model;
    private final String configuredKey;
    private final Duration timeout;
    private final String offlineUrl;
    private final long probeTimeoutMs;
    private final long probeCacheMs;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofMillis(1500))
            .build();
    private final Object lock = new Object();

    private volatile boolean offlineSimulated;
    private volatile ResolvedKey resolvedKey;
    private volatile Probe cachedProbe;
    private volatile long cachedAt;

    public CloudGateway(String baseUrl, String model, String configuredKey,
                        Duration timeout, String offlineUrl, long probeTimeoutMs,
                        long probeCacheMs) {
        this.baseUrl = baseUrl == null ? "" : baseUrl.replaceAll("/+$", "");
        this.model = model == null || model.isBlank() ? "deepseek-flash" : model.strip();
        this.configuredKey = configuredKey == null ? "" : configuredKey;
        this.timeout = timeout == null ? Duration.ofSeconds(120) : timeout;
        this.offlineUrl = offlineUrl == null || offlineUrl.isBlank()
                ? HybridConfig.DEFAULT_OFFLINE_PROBE_URL : offlineUrl.strip();
        this.probeTimeoutMs = probeTimeoutMs <= 0 ? 1500 : probeTimeoutMs;
        this.probeCacheMs = Math.max(0, probeCacheMs);
    }

    /** Результат пробы облака. */
    public record Probe(boolean available, long latencyMs, Instant checkedAt,
                        String reason) {
        public Probe {
            checkedAt = checkedAt == null ? Instant.now() : checkedAt;
            reason = reason == null || reason.isBlank() ? null : reason;
        }
    }

    /** Ошибка облака: текст без ключа. */
    public static final class CloudUnavailableException extends RuntimeException {
        public CloudUnavailableException(String message) {
            super(message);
        }

        public CloudUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private record ResolvedKey(String value, String source) {
    }

    /** Модель облака. */
    public String model() {
        return model;
    }

    /** Базовый адрес облака без завершающего слэша. */
    public String baseUrl() {
        return baseUrl;
    }

    /** Включена ли имитация офлайна. */
    public boolean offlineSimulated() {
        return offlineSimulated;
    }

    /**
     * Переключает имитацию офлайна и сбрасывает кэш пробы, чтобы статус сразу
     * показывал новое состояние.
     *
     * @param value {@code true} — проба идёт на {@code offlineUrl}
     */
    public void setOfflineSimulated(boolean value) {
        synchronized (lock) {
            this.offlineSimulated = value;
            this.cachedProbe = null;
            this.cachedAt = 0L;
        }
    }

    @Override
    public ModelDescriptor descriptor() {
        return port(keyOrEmpty(resolveKey().value())).descriptor();
    }

    /**
     * {@inheritDoc}
     *
     * @throws CloudUnavailableException если ключ не задан или облако не ответило
     */
    @Override
    public ChatResult chat(ChatCommand command) {
        ResolvedKey key = resolveKey();
        if (key.value() == null) {
            throw new CloudUnavailableException("Облако недоступно: ключ не задан");
        }
        try {
            // В офлайне вызов тоже идёт на закрытый порт: соединение не
            // устанавливается, облачные токены не тратятся.
            return port(key.value(), targetUrl()).chat(command);
        } catch (CloudUnavailableException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new CloudUnavailableException("Облако недоступно: "
                    + sanitize(message(e), key.value()), e);
        }
    }

    /** Цены облачной модели из её дескриптора. */
    public Pricing pricing() {
        return port(keyOrEmpty(resolveKey().value())).descriptor().pricing();
    }

    /** Доступно ли облако; сеть опрашивается не чаще {@code probeCacheMs}. */
    public boolean available() {
        return probe().available();
    }

    /** Причина недоступности облака или {@code null}, если оно доступно. */
    public String reason() {
        return probe().reason();
    }

    /**
     * Проба облака с кэшем. При имитации офлайна запрос идёт на
     * {@code offlineUrl}, поэтому результат — «недоступно».
     *
     * @return результат пробы
     */
    public Probe probe() {
        Probe cached = cachedProbe;
        long now = System.currentTimeMillis();
        if (cached != null && now - cachedAt <= probeCacheMs) {
            return cached;
        }
        synchronized (lock) {
            cached = cachedProbe;
            now = System.currentTimeMillis();
            if (cached != null && now - cachedAt <= probeCacheMs) {
                return cached;
            }
            Probe fresh = probeNow();
            cachedProbe = fresh;
            cachedAt = System.currentTimeMillis();
            return fresh;
        }
    }

    private Probe probeNow() {
        ResolvedKey key = resolveKey();
        if (key.value() == null) {
            return new Probe(false, 0L, Instant.now(), "ключ облака не задан");
        }
        String target = targetUrl() + "/models";
        long started = System.nanoTime();
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(target))
                    .timeout(Duration.ofMillis(probeTimeoutMs))
                    .header("Authorization", "Bearer " + key.value())
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            HttpResponse<Void> response = http.send(request,
                    HttpResponse.BodyHandlers.discarding());
            long latencyMs = Math.max(0, (System.nanoTime() - started) / 1_000_000);
            if (response.statusCode() == 200) {
                return new Probe(true, latencyMs, Instant.now(), null);
            }
            return new Probe(false, latencyMs, Instant.now(),
                    "проба облака: HTTP " + response.statusCode());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Probe(false, 0L, Instant.now(), "проба облака прервана");
        } catch (Exception e) {
            long latencyMs = Math.max(0, (System.nanoTime() - started) / 1_000_000);
            return new Probe(false, latencyMs, Instant.now(),
                    "проба облака не прошла: " + sanitize(message(e), key.value()));
        }
    }

    /**
     * Источник ключа: {@code config}, {@code env}, {@code keychain} или
     * {@code none}. Значение ключа не отдаётся.
     */
    public String keySource() {
        return resolveKey().source();
    }

    private ResolvedKey resolveKey() {
        ResolvedKey cached = resolvedKey;
        if (cached != null) {
            return cached;
        }
        synchronized (lock) {
            cached = resolvedKey;
            if (cached != null) {
                return cached;
            }
            ResolvedKey fresh = resolveKeyNow();
            resolvedKey = fresh;
            return fresh;
        }
    }

    private ResolvedKey resolveKeyNow() {
        if (!configuredKey.isBlank()) {
            return new ResolvedKey(configuredKey.strip(), "config");
        }
        String env = System.getenv("DEEPSEEK_API_KEY");
        boolean envPresent = env != null && !env.isBlank();
        try {
            String value = DeepSeekKeyResolver.resolve(null);
            if (value == null || value.isBlank()) {
                return new ResolvedKey(null, "none");
            }
            return new ResolvedKey(value.strip(), envPresent ? "env" : "keychain");
        } catch (RuntimeException e) {
            return new ResolvedKey(null, "none");
        }
    }

    private DeepSeekModelPort port(String key) {
        return port(key, baseUrl);
    }

    private DeepSeekModelPort port(String key, String url) {
        return new DeepSeekModelPort(url, model, key, timeout);
    }

    /** Куда идут проба и вызов: в офлайне — на заведомо закрытый адрес. */
    private String targetUrl() {
        return offlineSimulated ? offlineUrl : baseUrl;
    }

    private static String keyOrEmpty(String value) {
        return value == null ? "" : value;
    }

    /** Убирает значение ключа из текста ошибки, если провайдер его повторил. */
    private static String sanitize(String text, String key) {
        String value = text == null || text.isBlank() ? "нет ответа" : text;
        if (key != null && !key.isBlank()) {
            value = value.replace(key, "[ключ]");
        }
        return value;
    }

    private static String message(Throwable e) {
        String text = e.getMessage();
        return text == null || text.isBlank() ? e.getClass().getSimpleName() : text;
    }
}
