package ru.pyshkov.huginn.agent.hybrid;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import ru.pyshkov.huginn.core.AgentMessage;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.Role;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Самотест офлайн-режима облачного шлюза Дня 30.
 *
 * <p>Внешней сети нет: «облако» — loopback-сервер, офлайн — заведомо закрытый
 * порт {@code 127.0.0.1:1}. Проверяется, что в офлайне ни проба, ни вызов не
 * доходят до облака, а ключ не попадает в тексты ошибок.</p>
 */
public final class CloudGatewaySelfTest {

    private static final String KEY = "test-key-not-a-secret";
    private static final String OFFLINE_URL = "http://127.0.0.1:1";
    private static final String RESPONSE = "{\"data\":[]}";

    public static void main(String[] args) throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            respond(exchange, RESPONSE);
        });
        server.start();
        try {
            CloudGateway gateway = new CloudGateway(
                    "http://127.0.0.1:" + server.getAddress().getPort(),
                    "deepseek-flash", KEY, Duration.ofSeconds(2), OFFLINE_URL, 500L, 0L);
            onlineProbe(gateway, requests);
            offlineProbe(gateway, requests);
            offlineChat(gateway, requests);
            onlineChat(gateway, requests);
        } finally {
            server.stop(0);
        }
        System.out.println("CloudGatewaySelfTest OK");
    }

    /** До офлайна проба идёт на loopback и видит доступное облако. */
    private static void onlineProbe(CloudGateway gateway, AtomicInteger requests) {
        int before = requests.get();
        CloudGateway.Probe probe = gateway.probe();
        require(probe.available(), "проба до офлайна: " + probe);
        require(probe.reason() == null, "причина доступной пробы: " + probe.reason());
        require(requests.get() == before + 1, "проба не дошла до loopback: "
                + (requests.get() - before));
    }

    /** В офлайне проба идёт на закрытый порт и не трогает loopback. */
    private static void offlineProbe(CloudGateway gateway, AtomicInteger requests) {
        gateway.setOfflineSimulated(true);
        int before = requests.get();
        CloudGateway.Probe probe = gateway.probe();
        require(!probe.available(), "проба в офлайне доступна: " + probe);
        require(probe.reason() != null && !probe.reason().isBlank(),
                "нет причины недоступности: " + probe);
        require(!probe.reason().contains(KEY), "ключ в причине пробы: " + probe.reason());
        require(requests.get() == before, "офлайн-проба дошла до loopback: "
                + (requests.get() - before));
    }

    /** В офлайне вызов получает отказ соединения, а не ответ облака. */
    private static void offlineChat(CloudGateway gateway, AtomicInteger requests) {
        int before = requests.get();
        String error = chatError(gateway);
        require(error.contains("Облако недоступно"),
                "текст ошибки офлайна: " + error);
        require(!error.contains(KEY), "ключ в тексте ошибки: " + error);
        require(requests.get() == before, "офлайн-chat дошёл до loopback: "
                + (requests.get() - before));
    }

    /** Без офлайна вызов снова уходит в облако (loopback видит запрос). */
    private static void onlineChat(CloudGateway gateway, AtomicInteger requests) {
        gateway.setOfflineSimulated(false);
        int before = requests.get();
        try {
            gateway.chat(command());
        } catch (RuntimeException e) {
            require(!String.valueOf(e.getMessage()).contains(KEY),
                    "ключ в ошибке онлайн-хода: " + e.getMessage());
        }
        require(requests.get() == before + 1, "онлайн-chat не дошёл до loopback: "
                + (requests.get() - before));
    }

    private static String chatError(CloudGateway gateway) {
        try {
            gateway.chat(command());
        } catch (CloudGateway.CloudUnavailableException e) {
            return String.valueOf(e.getMessage());
        } catch (RuntimeException e) {
            return String.valueOf(e.getMessage());
        }
        throw new AssertionError("офлайн chat завершился без ошибки");
    }

    private static ChatCommand command() {
        AgentMessage user = new AgentMessage("cloud-1", Role.USER, "ping", List.of(),
                null, null, null, Instant.now());
        return new ChatCommand(List.of(user), List.of(), 0.0, 16, true, List.of(),
                "hybrid-cloud", null);
    }

    private static void respond(HttpExchange exchange, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
