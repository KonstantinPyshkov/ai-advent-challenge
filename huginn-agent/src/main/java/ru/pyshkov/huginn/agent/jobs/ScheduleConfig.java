package ru.pyshkov.huginn.agent.jobs;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Настройки планировщика из {@code config/scheduler.json}. Конфиг задаёт
 * умолчания и имена инструментов; задачи живут в SQLite.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ScheduleConfig(
        boolean enabled,
        String server,
        String collectTool,
        String saveTool,
        String readTool,
        String defaultPair,
        int defaultCollectSeconds,
        int defaultSummarySeconds,
        int minCollectSeconds,
        int toolTimeoutSeconds
) {

    private static final ObjectMapper JSON = new ObjectMapper();

    public static ScheduleConfig defaults() {
        return new ScheduleConfig(true, "monitor", "collect_quote", "save_quote",
                "read_period", "ETHUSD", 30, 120, 5, 15);
    }

    public ScheduleConfig {
        server = blank(server) ? "monitor" : server.strip();
        collectTool = blank(collectTool) ? "collect_quote" : collectTool.strip();
        saveTool = blank(saveTool) ? "save_quote" : saveTool.strip();
        readTool = blank(readTool) ? "read_period" : readTool.strip();
        defaultPair = blank(defaultPair) ? "ETHUSD" : defaultPair.strip();
        defaultCollectSeconds = defaultCollectSeconds <= 0 ? 30 : defaultCollectSeconds;
        defaultSummarySeconds = defaultSummarySeconds <= 0 ? 120 : defaultSummarySeconds;
        minCollectSeconds = minCollectSeconds <= 0 ? 5 : minCollectSeconds;
        toolTimeoutSeconds = toolTimeoutSeconds <= 0 ? 15 : toolTimeoutSeconds;
    }

    /** Битый или отсутствующий конфиг выключает планировщик, приложение живёт. */
    public static ScheduleConfig load(Path path) {
        if (path == null || !Files.exists(path)) {
            return defaults();
        }
        try {
            ScheduleConfig config = JSON.readValue(path.toFile(), ScheduleConfig.class);
            return config == null ? defaults() : config;
        } catch (IOException | RuntimeException e) {
            System.err.println("Планировщик выключен: некорректный конфиг " + path
                    + " (" + e.getMessage() + ")");
            ScheduleConfig fallback = defaults();
            return new ScheduleConfig(false, fallback.server(), fallback.collectTool(),
                    fallback.saveTool(), fallback.readTool(), fallback.defaultPair(),
                    fallback.defaultCollectSeconds(), fallback.defaultSummarySeconds(),
                    fallback.minCollectSeconds(), fallback.toolTimeoutSeconds());
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
