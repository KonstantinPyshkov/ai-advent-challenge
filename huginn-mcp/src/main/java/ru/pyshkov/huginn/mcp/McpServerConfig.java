package ru.pyshkov.huginn.mcp;

import java.util.List;
import java.util.Map;

/**
 * Описание MCP-сервера из {@code config/mcp-servers.json}.
 *
 * @param runner       docker или stdio
 * @param image        образ для runner=docker
 * @param command      команда для runner=stdio
 * @param args         аргументы команды для runner=stdio
 * @param env          переменные окружения: для docker идут как -e, для stdio в процесс
 */
public record McpServerConfig(
        String name,
        String runner,
        String image,
        String command,
        List<String> args,
        Map<String, String> env,
        int timeoutSeconds,
        String namespace,
        List<String> excludeTools,
        boolean enabled,
        List<String> volumes
) {

    /** Только named volume: {@code имя:/путь}; пути хоста запрещены. */
    private static final String NAMED_VOLUME = "[A-Za-z0-9][A-Za-z0-9_.-]*:/[A-Za-z0-9_./-]+";

    public McpServerConfig {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("У MCP-сервера нет имени");
        }
        runner = runner == null || runner.isBlank() ? "docker" : runner.strip();
        args = args == null ? List.of() : List.copyOf(args);
        env = env == null ? Map.of() : Map.copyOf(env);
        excludeTools = excludeTools == null ? List.of() : List.copyOf(excludeTools);
        volumes = volumes == null ? List.of() : List.copyOf(volumes);
        timeoutSeconds = timeoutSeconds <= 0 ? 20 : timeoutSeconds;
        namespace = namespace == null || namespace.isBlank() ? "collision" : namespace.strip();
        for (String volume : volumes) {
            if (volume == null || !volume.matches(NAMED_VOLUME)) {
                throw new IllegalArgumentException("Недопустимый volume у сервера " + name
                        + ": " + volume + " (разрешён только named volume имя:/путь)");
            }
        }
        if ("docker".equals(runner) && (image == null || image.isBlank())) {
            throw new IllegalArgumentException("Для docker-сервера не задан образ: " + name);
        }
        if ("stdio".equals(runner) && (command == null || command.isBlank())) {
            throw new IllegalArgumentException("Для stdio-сервера не задана команда: " + name);
        }
    }

    /** Конфиг без volumes: для stdio, тестов и старых вызовов. */
    public McpServerConfig(String name, String runner, String image, String command,
                           List<String> args, Map<String, String> env, int timeoutSeconds,
                           String namespace, List<String> excludeTools, boolean enabled) {
        this(name, runner, image, command, args, env, timeoutSeconds, namespace,
                excludeTools, enabled, List.of());
    }

    public boolean excludes(String toolName) {
        return excludeTools.contains(toolName);
    }
}
