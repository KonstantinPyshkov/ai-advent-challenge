package ru.pyshkov.huginn.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import ru.pyshkov.huginn.agent.hybrid.CloudGateway;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Самотест проверки ключа в клиентских ресурсах Дня 30. */
public final class CloudKeyGuardSelfTest {

    private static final String KEY = "test-key-not-a-secret";

    public static void main(String[] args) throws Exception {
        dirtyAssets();
        cleanAssets();
        payloadCheck();
        realClasspath();
        cloudStatus();
        System.out.println("CloudKeyGuardSelfTest OK");
    }

    private static void dirtyAssets() {
        Map<String, String> assets = new LinkedHashMap<>();
        assets.put("index.html", "<html>чисто</html>");
        assets.put("app.js", "const key = '" + KEY + "';");
        assets.put("styles.css", "body {}");
        CloudKeyGuard guard = new CloudKeyGuard(KEY, assets);
        CloudKeyGuard.Check check = guard.checkStatic();
        require(check.keyInClient(), "ключ в app.js не найден");
        require(check.foundIn().equals(List.of("app.js")),
                "foundIn: " + check.foundIn());
        require(check.checkedAssets().containsAll(List.of("index.html", "app.js",
                        "styles.css")),
                "checkedAssets: " + check.checkedAssets());
        require(!check.foundIn().toString().contains(KEY),
                "foundIn содержит ключ: " + check.foundIn());
        require(!check.toString().contains(KEY), "Check содержит ключ");
    }

    private static void cleanAssets() {
        Map<String, String> assets = Map.of(
                "index.html", "<html>Гибрид</html>",
                "app.js", "fetch('/api/cloud/status')",
                "styles.css", ".hybrid {}",
                "control.css", ".control {}");
        CloudKeyGuard guard = new CloudKeyGuard(KEY, assets);
        CloudKeyGuard.Check check = guard.checkStatic();
        require(!check.keyInClient(), "чистые файлы дали keyInClient");
        require(check.foundIn().isEmpty(), "foundIn чистых файлов: "
                + check.foundIn());
        require(check.checkedAssets().size() == 4, "checkedAssets: "
                + check.checkedAssets());
        CloudKeyGuard noKey = new CloudKeyGuard(null, assets);
        require(!noKey.checkStatic().keyInClient(), "без ключа что-то найдено");
        CloudKeyGuard emptyKey = new CloudKeyGuard("   ", assets);
        require(!emptyKey.checkStatic().keyInClient(), "пустой ключ что-то нашёл");
    }

    private static void payloadCheck() {
        Map<String, String> assets = Map.of("app.js", "clean");
        CloudKeyGuard guard = new CloudKeyGuard(KEY, assets);
        Map<String, Object> clean = new LinkedHashMap<>();
        clean.put("available", true);
        clean.put("model", "deepseek-flash");
        clean.put("keySource", "keychain");
        CloudKeyGuard.Check cleanCheck = guard.check(clean);
        require(!cleanCheck.keyInClient(), "чистый payload дал keyInClient");
        require(!cleanCheck.checkedAssets().contains(CloudKeyGuard.PAYLOAD_LABEL),
                "payload проверен без ключа");

        Map<String, Object> dirty = new LinkedHashMap<>();
        dirty.put("model", "deepseek-flash");
        dirty.put("leak", "Bearer " + KEY);
        CloudKeyGuard.Check dirtyCheck = guard.check(dirty);
        require(dirtyCheck.keyInClient(), "ключ в payload не найден");
        require(dirtyCheck.foundIn().contains(CloudKeyGuard.PAYLOAD_LABEL),
                "foundIn payload: " + dirtyCheck.foundIn());
        require(dirtyCheck.checkedAssets().contains(CloudKeyGuard.PAYLOAD_LABEL),
                "checkedAssets payload: " + dirtyCheck.checkedAssets());
        require(!dirtyCheck.foundIn().toString().contains(KEY),
                "foundIn payload содержит ключ");
        require(!dirtyCheck.toString().contains(KEY),
                "результат payload содержит ключ");
    }

    private static void realClasspath() {
        CloudKeyGuard guard = new CloudKeyGuard(KEY);
        CloudKeyGuard.Check check = guard.checkStatic();
        require(!check.keyInClient(), "синтетический ключ найден в реальной статике: "
                + check.foundIn());
        require(!check.checkedAssets().isEmpty(),
                "реальная статика не прочитана из classpath");
        require(check.checkedAssets().contains("index.html"),
                "index.html не проверен: " + check.checkedAssets());
        require(check.checkedAssets().contains("app.js"),
                "app.js не проверен: " + check.checkedAssets());
    }

    private static void cloudStatus() throws Exception {
        CloudGateway fake = new CloudGateway("http://127.0.0.1:1", "deepseek-flash",
                "", Duration.ofMillis(100), "http://127.0.0.1:1", 100, 0) {
            @Override
            public Probe probe() {
                return new Probe(false, 0L, Instant.now(), "тестовая проба");
            }

            @Override
            public String keySource() {
                return "none";
            }
        };
        CloudController controller = new CloudController(fake,
                new CloudKeyGuard(KEY, Map.of()));
        Map<String, Object> payload = controller.status();
        for (String field : List.of("available", "latencyMs", "model", "provider",
                "keySource", "keyInClient", "proxy", "checkedAssets", "checkedAt")) {
            require(payload.containsKey(field), "в /api/cloud/status нет поля " + field);
        }
        require("server".equals(payload.get("proxy")), "proxy: " + payload.get("proxy"));
        require(Boolean.FALSE.equals(payload.get("keyInClient")),
                "keyInClient: " + payload.get("keyInClient"));
        require("deepseek".equals(payload.get("provider")), "provider");
        String json = new ObjectMapper().writeValueAsString(payload);
        require(!json.contains(KEY), "ключ попал в /api/cloud/status: " + json);
        require(!json.contains("Bearer"), "в /api/cloud/status попал заголовок: " + json);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
