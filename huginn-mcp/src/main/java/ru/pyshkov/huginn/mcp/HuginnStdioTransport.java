package ru.pyshkov.huginn.mcp;

import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.client.transport.StdioClientTransport;
import io.modelcontextprotocol.json.McpJsonMapper;

import java.nio.file.Path;
import java.util.Map;

/**
 * Stdio-транспорт с предсказуемым окружением: рабочий каталог вне дома и
 * только разрешённые переменные. Ключи приложения в процесс сервера не
 * попадают.
 */
public final class HuginnStdioTransport extends StdioClientTransport {

    private static final String[] ALLOWED_ENV = {
            "PATH", "HOME", "LANG", "LC_ALL", "DOCKER_HOST", "DOCKER_CONFIG", "TMPDIR"
    };

    private final Path workDir;

    public HuginnStdioTransport(ServerParameters parameters, McpJsonMapper mapper, Path workDir) {
        super(parameters, mapper);
        this.workDir = workDir;
    }

    @Override
    protected ProcessBuilder getProcessBuilder() {
        ProcessBuilder builder = new ProcessBuilder();
        builder.directory(workDir.toFile());
        Map<String, String> env = builder.environment();
        env.clear();
        for (String key : ALLOWED_ENV) {
            String value = System.getenv(key);
            if (value != null && !value.isBlank()) {
                env.put(key, value);
            }
        }
        return builder;
    }
}
