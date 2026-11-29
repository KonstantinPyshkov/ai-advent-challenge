package ru.pyshkov.huginn.agent.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.pyshkov.huginn.core.ToolContext;
import ru.pyshkov.huginn.core.ToolPort;
import ru.pyshkov.huginn.core.ToolResult;
import ru.pyshkov.huginn.core.ToolSpec;

import java.time.Clock;
import java.time.Duration;

public final class ToolInvokerSelfTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    public static void main(String[] args) {
        ToolInvoker invoker = new ToolInvoker();
        ToolContext context = new ToolContext("s", Clock.systemDefaultZone(), "привет");

        ToolResult ok = invoker.invoke(ToolBinding.local(tool("ok", 0, false)), args(),
                context, Duration.ofSeconds(2));
        require(!ok.error() && "ok".equals(ok.content()), "успешный вызов: " + ok);

        ToolResult slow = invoker.invoke(ToolBinding.local(tool("slow", 300, false)), args(),
                context, Duration.ofMillis(50));
        require(slow.error(), "таймаут должен быть ошибкой");
        require(slow.content().contains("таймаут"), "текст таймаута: " + slow.content());

        ToolResult failed = invoker.invoke(ToolBinding.local(tool("bad", 0, true)), args(),
                context, Duration.ofSeconds(2));
        require(failed.error(), "исключение должно стать ошибкой результата");
        require(failed.content().contains("сломалось"), "текст ошибки: " + failed.content());

        System.out.println("ToolInvokerSelfTest OK");
    }

    private static JsonNode args() {
        return JSON.createObjectNode();
    }

    private static ToolPort tool(String name, long sleepMillis, boolean fail) {
        return new ToolPort() {
            @Override
            public ToolSpec spec() {
                return new ToolSpec(name, name, null);
            }

            @Override
            public ToolResult execute(JsonNode arguments, ToolContext context) {
                try {
                    Thread.sleep(sleepMillis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                if (fail) {
                    throw new IllegalStateException("сломалось");
                }
                return new ToolResult(null, name, "ok", false);
            }
        };
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
