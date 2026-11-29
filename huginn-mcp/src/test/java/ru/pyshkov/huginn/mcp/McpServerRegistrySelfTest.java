package ru.pyshkov.huginn.mcp;

import ru.pyshkov.huginn.core.ToolContext;
import ru.pyshkov.huginn.core.ToolResult;

import java.io.File;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Проверка нескольких соединений: коллизия, маршрутизация и закрытие. */
public final class McpServerRegistrySelfTest {

    public static void main(String[] args) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = Arrays.stream(System.getProperty("java.class.path")
                        .split(File.pathSeparator))
                .filter(entry -> !entry.isBlank())
                .map(entry -> Path.of(entry).toAbsolutePath().normalize().toString())
                .collect(Collectors.joining(File.pathSeparator));

        McpServerConfig first = config("first", java, classpath);
        McpServerConfig second = config("second", java, classpath);
        McpServerRegistry registry = new McpServerRegistry(List.of(first, second));
        try {
            registry.startAll();
            require(registry.statuses().stream()
                            .allMatch(status -> "connected".equals(status.state())),
                    "не все соединения подключены: " + registry.statuses());
            require(registry.tools().size() == 2,
                    "ожидалось 2 инструмента, получено " + registry.tools().size());
            List<String> names = registry.tools().stream()
                    .map(tool -> tool.adapter().spec().name())
                    .sorted()
                    .toList();
            require(names.equals(List.of("first__shared", "second__shared")),
                    "префиксы: " + names);

            Map<String, Object> firstTool = registry.statuses().stream()
                    .filter(status -> status.name().equals("first"))
                    .flatMap(status -> status.tools().stream())
                    .findFirst()
                    .orElseThrow();
            require("shared".equals(firstTool.get("name")),
                    "исходное имя: " + firstTool);
            require("first__shared".equals(firstTool.get("exposedName")),
                    "exposedName: " + firstTool);

            ToolResult firstResult = registry.tools().stream()
                    .filter(tool -> tool.server().equals("first"))
                    .findFirst()
                    .orElseThrow()
                    .adapter()
                    .execute(new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode(),
                            new ToolContext("test", Clock.systemUTC(), ""));
            require(!firstResult.error() && "first".equals(firstResult.content()),
                    "маршрут first: " + firstResult);

            ToolResult secondResult = registry.tools().stream()
                    .filter(tool -> tool.server().equals("second"))
                    .findFirst()
                    .orElseThrow()
                    .adapter()
                    .execute(new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode(),
                            new ToolContext("test", Clock.systemUTC(), ""));
            require(!secondResult.error() && "second".equals(secondResult.content()),
                    "маршрут second: " + secondResult);

            String catalog = registry.catalogBlock();
            require(catalog.contains("подключено 2 из 2"), "catalog count: " + catalog);
            require(catalog.contains("методов 2"), "catalog methods: " + catalog);
            require(catalog.contains("first__shared") && catalog.contains("second__shared"),
                    "catalog names: " + catalog);
        } finally {
            registry.close();
        }

        require(registry.tools().isEmpty(), "после close каталог должен быть пуст");
        require(registry.statuses().stream()
                        .allMatch(status -> "unavailable".equals(status.state())),
                "после close соединения должны быть unavailable: " + registry.statuses());
        require(registry.catalogBlock().contains("подключено 0 из 2"),
                "catalog после close: " + registry.catalogBlock());

        require(registry.reconnect("first"), "reconnect first не удался");
        require(registry.tools().size() == 1, "после reconnect ожидался 1 метод: "
                + registry.tools().size());
        require(registry.tools().get(0).adapter().spec().name().equals("shared"),
                "после reconnect имя: " + registry.tools().get(0).adapter().spec().name());
        require(registry.catalogBlock().contains("подключено 1 из 2"),
                "catalog после reconnect: " + registry.catalogBlock());
        registry.close();
        System.out.println("McpServerRegistrySelfTest OK");
    }

    private static McpServerConfig config(String name, String java, String classpath) {
        return new McpServerConfig(
                name, "stdio", null, java,
                List.of("-cp", classpath, RegistryTestServerMain.class.getName(), name),
                Map.of(), 20, "collision", List.of(), true);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
