package ru.pyshkov.huginn.agent.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Самотест сервиса переключения моделей на локальном фейковом Ollama-сервере. */
public final class ModelSwitchServiceSelfTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TAGS = "{\"models\":["
            + "{\"name\":\"qwen3:8b\",\"size\":5000000000},"
            + "{\"name\":\"llama3:8b\",\"size\":4000000000}]}";

    public static void main(String[] args) throws Exception {
        Set<String> loaded = ConcurrentHashMap.newKeySet();
        List<String> events = Collections.synchronizedList(new ArrayList<>());
        List<String> generateBodies = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger requests = new AtomicInteger();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/tags", exchange -> {
            requests.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 200, TAGS);
        });
        server.createContext("/api/ps", exchange -> {
            requests.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 200, runningJson(loaded));
        });
        server.createContext("/api/generate", exchange -> {
            requests.incrementAndGet();
            String body = new String(exchange.getRequestBody().readAllBytes(),
                    StandardCharsets.UTF_8);
            generateBodies.add(body);
            JsonNode root = JSON.readTree(body);
            String model = root.path("model").asText();
            JsonNode keepAlive = root.path("keep_alive");
            if (keepAlive.isNumber() && keepAlive.asLong() == 0) {
                loaded.remove(model);
                events.add("unload:" + model);
                respond(exchange, 200, "{\"model\":\"" + model
                        + "\",\"done\":true,\"done_reason\":\"unload\"}");
            } else {
                loaded.add(model);
                events.add("load:" + model);
                respond(exchange, 200, "{\"model\":\"" + model
                        + "\",\"done\":true,\"done_reason\":\"load\","
                        + "\"load_duration\":250000000,\"total_duration\":300000000}");
            }
        });
        server.start();

        Path requestsDir = Files.createTempDirectory("huginn-switch-requests-");
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            ModelPortFactory factory = new ModelPortFactory(
                    base, "http://127.0.0.1:1", "test-key", Duration.ofSeconds(2),
                    false, 8192, 8192, 2, false, requestsDir, 5);
            DelegatingModelPort port = new DelegatingModelPort();
            ModelSwitchService service = new ModelSwitchService(base, factory, port);

            List<ModelSwitchService.LocalModel> before = service.listLocalModels();
            require(before.size() == 2, "listLocalModels: " + before.size());
            require(before.stream().noneMatch(ModelSwitchService.LocalModel::loaded),
                    "до загрузки моделей не должно быть loaded");

            ModelSwitchService.SwitchResult first =
                    service.switchTo("qwen3:8b", 4096, null);
            require("qwen3:8b".equals(first.model()), "first.model: " + first.model());
            require("ollama".equals(first.provider()), "first.provider: " + first.provider());
            require(first.numCtx() == 4096, "first.numCtx: " + first.numCtx());
            require("30m".equals(first.keepAlive()), "first.keepAlive: " + first.keepAlive());
            require(first.loadMs() == 250, "first.loadMs: " + first.loadMs());
            require(first.unloadedModel() == null,
                    "first.unloadedModel: " + first.unloadedModel());
            require(port.current() != null, "делегат не установлен");
            require("qwen3:8b".equals(port.descriptor().id()),
                    "descriptor.id: " + port.descriptor().id());
            require(port.descriptor().contextLimit() == 4096,
                    "descriptor.contextLimit: " + port.descriptor().contextLimit());
            require(List.copyOf(events).equals(List.of("load:qwen3:8b")),
                    "events: " + events);
            require(keepAliveOf(generateBodies, "qwen3:8b", "load") != null,
                    "load-запрос без keep_alive");

            ModelSwitchService.SwitchResult second =
                    service.switchTo("llama3:8b", 2048, "10m");
            require(second.loadMs() == 250, "second.loadMs: " + second.loadMs());
            require("qwen3:8b".equals(second.unloadedModel()),
                    "second.unloadedModel: " + second.unloadedModel());
            require(List.copyOf(events).equals(List.of("load:qwen3:8b",
                    "unload:qwen3:8b", "load:llama3:8b")), "events: " + events);
            require("10m".equals(keepAliveOf(generateBodies, "llama3:8b", "load")),
                    "keep_alive новой модели: " + keepAliveOf(generateBodies, "llama3:8b", "load"));
            require(isNumericZero(keepAliveOf(generateBodies, "qwen3:8b", "unload")),
                    "unload должен отправлять keep_alive: 0, а не "
                            + keepAliveOf(generateBodies, "qwen3:8b", "unload"));
            require("llama3:8b".equals(port.descriptor().id()),
                    "descriptor.id: " + port.descriptor().id());
            require(port.descriptor().contextLimit() == 2048,
                    "descriptor.contextLimit: " + port.descriptor().contextLimit());
            require(service.runningModels().size() == 1
                            && "llama3:8b".equals(service.runningModels().get(0).name()),
                    "runningModels: " + service.runningModels());

            int beforeRepeat = requests.get();
            ModelSwitchService.SwitchResult repeated =
                    service.switchTo("llama3:8b", 2048, "10m");
            require(requests.get() == beforeRepeat,
                    "повторный switchTo сделал " + (requests.get() - beforeRepeat) + " запросов");
            require(repeated.unloadedModel() == null,
                    "повторный unloadedModel: " + repeated.unloadedModel());
            require(repeated.loadMs() == 250, "повторный loadMs: " + repeated.loadMs());

            ModelSwitchService.SwitchResult defaults =
                    service.switchTo("qwen3:8b", null, "5m");
            require(defaults.numCtx() == 8192, "numCtx по умолчанию: " + defaults.numCtx());
            require("5m".equals(defaults.keepAlive()),
                    "keepAlive по умолчанию: " + defaults.keepAlive());
            require("llama3:8b".equals(defaults.unloadedModel()),
                    "defaults.unloadedModel: " + defaults.unloadedModel());
            require(port.descriptor().contextLimit() == 8192,
                    "descriptor.contextLimit: " + port.descriptor().contextLimit());
            require("5m".equals(keepAliveOf(generateBodies, "qwen3:8b", "load")),
                    "keep_alive загрузки: " + keepAliveOf(generateBodies, "qwen3:8b", "load"));

            // В памяти две обычные модели и эмбеддинги: целевую не выгружаем,
            // bge не трогаем, лишнюю модель выгружаем.
            loaded.add("llama3:8b");
            loaded.add("bge-m3");
            events.clear();
            ModelSwitchService.SwitchResult multi =
                    service.switchTo("llama3:8b", 4096, "15m");
            require("qwen3:8b".equals(multi.unloadedModel()),
                    "multi.unloadedModel: " + multi.unloadedModel());
            require("llama3:8b".equals(port.descriptor().id()),
                    "multi descriptor.id: " + port.descriptor().id());
            require("llama3:8b".equals(service.currentModel()),
                    "currentModel: " + service.currentModel());
            require(service.currentNumCtx() == 4096,
                    "currentNumCtx: " + service.currentNumCtx());
            require("15m".equals(service.currentKeepAlive()),
                    "currentKeepAlive: " + service.currentKeepAlive());
            require(!loaded.contains("qwen3:8b"),
                    "старая модель должна выгрузиться: " + loaded);
            require(loaded.contains("bge-m3"),
                    "эмбеддинги не должны выгружаться: " + loaded);
            require(loaded.contains("llama3:8b"),
                    "целевая модель должна остаться: " + loaded);
            require(List.copyOf(events).equals(List.of("unload:qwen3:8b",
                    "load:llama3:8b")), "multi events: " + events);

            // Стартовая модель, отмеченная без сети, выгружается первым
            // переключением; эмбеддинги остаются в памяти.
            loaded.add("qwen3:8b");
            events.clear();
            generateBodies.clear();
            DelegatingModelPort restartedPort = new DelegatingModelPort();
            ModelSwitchService restarted =
                    new ModelSwitchService(base, factory, restartedPort);
            restarted.markInitial("llama3:8b");
            require("llama3:8b".equals(restarted.currentModel()),
                    "markInitial currentModel: " + restarted.currentModel());
            require(restarted.currentNumCtx() == 8192,
                    "markInitial currentNumCtx: " + restarted.currentNumCtx());
            require("30m".equals(restarted.currentKeepAlive()),
                    "markInitial currentKeepAlive: " + restarted.currentKeepAlive());
            ModelSwitchService.SwitchResult afterRestart =
                    restarted.switchTo("qwen3:8b", 2048, null);
            require("llama3:8b".equals(afterRestart.unloadedModel()),
                    "afterRestart.unloadedModel: " + afterRestart.unloadedModel());
            require(restartedPort.descriptor().contextLimit() == 2048,
                    "afterRestart contextLimit: "
                            + restartedPort.descriptor().contextLimit());
            require(!loaded.contains("llama3:8b"),
                    "стартовая модель должна выгрузиться: " + loaded);
            require(loaded.contains("bge-m3"),
                    "эмбеддинги не должны выгружаться после перезапуска: " + loaded);
            require(loaded.contains("qwen3:8b"),
                    "целевая модель должна загрузиться: " + loaded);
            require(List.copyOf(events).equals(List.of("unload:llama3:8b",
                    "load:qwen3:8b")), "afterRestart events: " + events);
        } finally {
            server.stop(0);
            Files.deleteIfExists(requestsDir);
        }
        System.out.println("ModelSwitchServiceSelfTest OK");
    }

    private static String runningJson(Set<String> loaded) {
        StringBuilder json = new StringBuilder("{\"models\":[");
        boolean first = true;
        for (String name : loaded) {
            if (!first) {
                json.append(',');
            }
            first = false;
            json.append("{\"name\":\"").append(name)
                    .append("\",\"size\":1000,\"size_vram\":900}");
        }
        return json.append("]}").toString();
    }

    /** keep_alive из последнего запроса /api/generate для модели и действия (load/unload). */
    private static String keepAliveOf(List<String> bodies, String model, String action) {
        synchronized (bodies) {
            for (int i = bodies.size() - 1; i >= 0; i--) {
                String body = bodies.get(i);
                try {
                    JsonNode root = JSON.readTree(body);
                    if (!model.equals(root.path("model").asText())) {
                        continue;
                    }
                    JsonNode keepAlive = root.path("keep_alive");
                    boolean unload = keepAlive.isNumber() && keepAlive.asLong() == 0;
                    if (("unload".equals(action)) == unload) {
                        if (keepAlive.isMissingNode()) {
                            return null;
                        }
                        return keepAlive.isTextual() ? keepAlive.asText() : keepAlive.toString();
                    }
                } catch (Exception e) {
                    throw new AssertionError("Некорректное тело запроса: " + body, e);
                }
            }
        }
        return null;
    }

    private static boolean isNumericZero(String value) {
        return "0".equals(value);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }
}
