package ru.pyshkov.huginn.agent.hybrid;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

/**
 * Атомарно сохраняет и читает отчёты гибридного прогона Дня 30.
 *
 * <p>Запись идёт во временный файл в том же каталоге и затем переименовывается,
 * поэтому прерванный прогон не оставляет полузаписанный JSON. Родительские
 * каталоги создаются при сохранении.</p>
 */
public final class HybridReportStore {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .configure(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, false);

    /**
     * Сохраняет отчёт.
     *
     * @param report отчёт
     * @param path   путь к JSON
     */
    public void save(HybridReport report, Path path) {
        if (report == null) {
            throw new IllegalArgumentException("Отчёт Дня 30 обязателен");
        }
        if (path == null) {
            throw new IllegalArgumentException("Путь отчёта Дня 30 обязателен");
        }
        Path absolute = path.toAbsolutePath();
        Path parent = absolute.getParent();
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path temp = absolute.resolveSibling(
                    absolute.getFileName() + ".tmp-" + UUID.randomUUID());
            try {
                MAPPER.writerWithDefaultPrettyPrinter().writeValue(temp.toFile(), report);
                try {
                    Files.move(temp, absolute, StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(temp, absolute, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Не удалось сохранить отчёт Дня 30 " + path
                    + ": " + e.getMessage(), e);
        }
    }

    /**
     * Читает отчёт.
     *
     * @param path путь к JSON
     * @return отчёт
     */
    public HybridReport load(Path path) {
        if (path == null) {
            throw new IllegalArgumentException("Путь отчёта Дня 30 обязателен");
        }
        if (!Files.exists(path)) {
            throw new IllegalStateException("Файл отчёта Дня 30 не найден: " + path);
        }
        if (!Files.isRegularFile(path)) {
            throw new IllegalStateException("Путь к отчёту Дня 30 не является файлом: "
                    + path);
        }
        String json;
        try {
            json = Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Не удалось прочитать отчёт Дня 30 " + path
                    + ": " + e.getMessage(), e);
        }
        try {
            HybridReport report = MAPPER.readValue(json, HybridReport.class);
            if (report == null) {
                throw new IllegalStateException("Файл отчёта Дня 30 пуст: " + path);
            }
            return report;
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Некорректный JSON в отчёте Дня 30 " + path
                    + ": " + e.getOriginalMessage(), e);
        }
    }
}
