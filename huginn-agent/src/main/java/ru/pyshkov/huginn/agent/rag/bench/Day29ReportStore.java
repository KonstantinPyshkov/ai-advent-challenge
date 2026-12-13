package ru.pyshkov.huginn.agent.rag.bench;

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
 * Атомарно сохраняет отчёты и {@code selected.json} Дня 29.
 *
 * <p>Запись идёт во временный файл в том же каталоге и затем переименовывается,
 * поэтому прерванный прогон не оставляет полузаписанный JSON. Родительские
 * каталоги создаются при сохранении.</p>
 */
public final class Day29ReportStore {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    /**
     * Сохраняет отчёт.
     *
     * @param report отчёт
     * @param path   путь к JSON
     */
    public void save(Day29Report report, Path path) {
        if (report == null) {
            throw new IllegalArgumentException("Отчёт обязателен");
        }
        saveValue(report, path);
    }

    /**
     * Сохраняет произвольный JSON-объект: например, {@code selected.json}.
     *
     * @param value значение для сериализации
     * @param path  путь к JSON
     */
    public void saveValue(Object value, Path path) {
        if (value == null) {
            throw new IllegalArgumentException("Значение отчёта обязательно");
        }
        if (path == null) {
            throw new IllegalArgumentException("Путь отчёта обязателен");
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
                MAPPER.writerWithDefaultPrettyPrinter().writeValue(temp.toFile(), value);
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
            throw new Day29BenchException("Не удалось сохранить отчёт Дня 29 " + path
                    + ": " + e.getMessage(), e);
        }
    }

    /**
     * Читает отчёт.
     *
     * @param path путь к JSON
     * @return отчёт
     */
    public Day29Report load(Path path) {
        if (path == null) {
            throw new IllegalArgumentException("Путь отчёта обязателен");
        }
        if (!Files.exists(path)) {
            throw new Day29BenchException("Файл отчёта Дня 29 не найден: " + path);
        }
        if (!Files.isRegularFile(path)) {
            throw new Day29BenchException("Путь к отчёту Дня 29 не является файлом: "
                    + path);
        }
        String json;
        try {
            json = Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new Day29BenchException("Не удалось прочитать отчёт Дня 29 " + path
                    + ": " + e.getMessage(), e);
        }
        try {
            Day29Report report = MAPPER.readValue(json, Day29Report.class);
            if (report == null) {
                throw new Day29BenchException("Файл отчёта Дня 29 пуст: " + path);
            }
            return report;
        } catch (Day29BenchException e) {
            throw e;
        } catch (JsonProcessingException e) {
            throw new Day29BenchException("Некорректный JSON в отчёте Дня 29 " + path
                    + ": " + e.getOriginalMessage(), e);
        } catch (RuntimeException e) {
            throw new Day29BenchException("Некорректные данные в отчёте Дня 29 " + path
                    + ": " + e.getMessage(), e);
        }
    }
}
