package ru.pyshkov.huginn.agent.rag.control;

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
 * Атомарно сохраняет и читает отчёты контрольного прогона.
 *
 * <p>Запись идёт во временный файл в том же каталоге и затем переименовывается,
 * поэтому прерванный прогон не оставляет полузаписанный JSON. Каталог отчёта
 * создаётся при сохранении.</p>
 */
public final class RagControlReportStore {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    /**
     * Сохраняет отчёт по пути роли.
     *
     * @param report отчёт
     * @param path   путь к JSON
     */
    public void save(RagControlReport report, Path path) {
        if (report == null) {
            throw new IllegalArgumentException("Отчёт обязателен");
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
            throw new RagControlException("Не удалось сохранить отчёт контрольного прогона "
                    + path + ": " + e.getMessage(), e);
        }
    }

    /**
     * Читает отчёт.
     *
     * @param path путь к JSON
     * @return отчёт
     */
    public RagControlReport load(Path path) {
        if (path == null) {
            throw new IllegalArgumentException("Путь отчёта обязателен");
        }
        if (!Files.exists(path)) {
            throw new RagControlException("Файл отчёта контрольного прогона не найден: "
                    + path);
        }
        if (!Files.isRegularFile(path)) {
            throw new RagControlException("Путь отчёта контрольного прогона "
                    + "не является файлом: " + path);
        }
        String json;
        try {
            json = Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new RagControlException("Не удалось прочитать отчёт контрольного "
                    + "прогона " + path + ": " + e.getMessage(), e);
        }
        try {
            RagControlReport report = MAPPER.readValue(json, RagControlReport.class);
            if (report == null) {
                throw new RagControlException("Файл отчёта контрольного прогона пуст: "
                        + path);
            }
            return report;
        } catch (RagControlException e) {
            throw e;
        } catch (JsonProcessingException e) {
            throw new RagControlException("Некорректный JSON в отчёте контрольного "
                    + "прогона " + path + ": " + e.getOriginalMessage(), e);
        } catch (RuntimeException e) {
            throw new RagControlException("Некорректные данные в отчёте контрольного "
                    + "прогона " + path + ": " + e.getMessage(), e);
        }
    }
}
