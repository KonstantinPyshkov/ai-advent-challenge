package ru.pyshkov.huginn.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ClassPathResource;
import ru.pyshkov.huginn.agent.model.DeepSeekKeyResolver;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Проверка, что ключ облака не попал в браузерные ресурсы и JSON-ответы.
 *
 * <p>Значение ключа берётся тем же резолвером, что и у облачного шлюза, и
 * никогда не возвращается наружу: {@link Check#foundIn()} содержит только имена
 * файлов (для payload — метку {@code api/cloud/status}). Проверяются статика
 * {@code index.html}, {@code app.js}, {@code styles.css}, {@code control.html},
 * {@code control.js}, {@code control.css}; недостающие файлы пропускаются.
 * Ничего не логируется.</p>
 */
public final class CloudKeyGuard {

    /** Статические файлы, которые видит браузер. */
    public static final List<String> DEFAULT_ASSETS = List.of(
            "index.html", "app.js", "styles.css",
            "control.html", "control.js", "control.css");

    /** Метка найденного ключа в сериализованном payload. */
    public static final String PAYLOAD_LABEL = "api/cloud/status";

    private final String configuredKey;
    private final Map<String, String> assets;
    private final ObjectMapper json = new ObjectMapper();

    private volatile String resolvedKey;
    private volatile boolean keyResolved;

    /**
     * Боевой конструктор: ключ резолвится лениво, статика читается из classpath.
     *
     * @param configuredKey ключ из настройки приложения (может быть пустым)
     */
    public CloudKeyGuard(String configuredKey) {
        this.configuredKey = configuredKey == null ? "" : configuredKey;
        this.assets = readClasspath(DEFAULT_ASSETS);
    }

    /** Конструктор для самотестов: ключ и содержимое файлов заданы явно. */
    CloudKeyGuard(String key, Map<String, String> assets) {
        this.configuredKey = "";
        this.assets = assets == null ? Map.of() : Map.copyOf(new LinkedHashMap<>(assets));
        this.resolvedKey = key;
        this.keyResolved = true;
    }

    /**
     * Проверяет статику и, если передан payload, его сериализацию.
     *
     * @param payload JSON-пейлоад ответа или {@code null}
     * @return результат без значения ключа
     */
    public Check check(Object payload) {
        List<String> checked = new ArrayList<>(assets.keySet());
        List<String> found = new ArrayList<>();
        String key = key();
        if (key != null && !key.isBlank()) {
            for (Map.Entry<String, String> entry : assets.entrySet()) {
                if (entry.getValue() != null && entry.getValue().contains(key)) {
                    found.add(entry.getKey());
                }
            }
            if (payload != null && serialize(payload).contains(key)) {
                checked.add(PAYLOAD_LABEL);
                found.add(PAYLOAD_LABEL);
            }
        }
        return new Check(!found.isEmpty(), List.copyOf(checked), List.copyOf(found));
    }

    /** Проверяет только статику, без JSON-пейлоада. */
    public Check checkStatic() {
        return check(null);
    }

    private String key() {
        if (!keyResolved) {
            synchronized (this) {
                if (!keyResolved) {
                    resolvedKey = resolve(configuredKey);
                    keyResolved = true;
                }
            }
        }
        return resolvedKey;
    }

    private String serialize(Object payload) {
        try {
            return json.writeValueAsString(payload);
        } catch (Exception e) {
            return "";
        }
    }

    private static String resolve(String configured) {
        try {
            return DeepSeekKeyResolver.resolve(configured);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Map<String, String> readClasspath(List<String> names) {
        Map<String, String> result = new LinkedHashMap<>();
        for (String name : names) {
            ClassPathResource resource = new ClassPathResource("static/" + name);
            if (!resource.exists()) {
                continue;
            }
            try (InputStream stream = resource.getInputStream()) {
                result.put(name, new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            } catch (Exception e) {
                // Файл не читается — считаем, что его нет: проверка не должна
                // ронять статус из-за одного ресурса.
            }
        }
        return Map.copyOf(result);
    }

    /**
     * Результат проверки.
     *
     * @param keyInClient   найден ли ключ в статике или payload
     * @param checkedAssets проверенные файлы
     * @param foundIn       где найден ключ: имена файлов или метка payload
     */
    public record Check(boolean keyInClient, List<String> checkedAssets,
                        List<String> foundIn) {
        public Check {
            checkedAssets = checkedAssets == null ? List.of() : List.copyOf(checkedAssets);
            foundIn = foundIn == null ? List.of() : List.copyOf(foundIn);
        }
    }
}
