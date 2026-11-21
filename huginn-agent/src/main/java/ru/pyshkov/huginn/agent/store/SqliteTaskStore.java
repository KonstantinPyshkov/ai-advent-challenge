package ru.pyshkov.huginn.agent.store;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.pyshkov.huginn.core.TaskStage;
import ru.pyshkov.huginn.core.TaskState;
import ru.pyshkov.huginn.core.TaskStore;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Хранит состояние задачи в той же SQLite-базе, что и остальные данные
 * агента. Благодаря этому этап, ожидаемое действие, анкета и результат
 * Java-задачи переживают перезапуск приложения.
 */
public final class SqliteTaskStore implements TaskStore {

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private static final TypeReference<Map<String, String>> DATA = new TypeReference<>() {
    };

    private final String url;

    public SqliteTaskStore(String dbPath) {
        this.url = toUrl(dbPath);
        initSchema();
    }

    @Override
    public synchronized Optional<TaskState> find(String sessionId) {
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement("""
                     SELECT session_id, kind, stage, step, expected_action, note, paused,
                            enabled, validation_passed, validation_message, data_json,
                            created_at, updated_at
                     FROM task_states WHERE session_id = ?
                     """)) {
            ps.setString(1, sessionId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(read(rs));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось прочитать состояние задачи " + sessionId, e);
        }
    }

    @Override
    public synchronized TaskState save(TaskState state) {
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement("""
                     INSERT INTO task_states
                         (session_id, kind, stage, step, expected_action, note, paused,
                          enabled, validation_passed, validation_message, data_json,
                          created_at, updated_at)
                     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                     ON CONFLICT(session_id) DO UPDATE SET
                         kind = excluded.kind,
                         stage = excluded.stage,
                         step = excluded.step,
                         expected_action = excluded.expected_action,
                         note = excluded.note,
                         paused = excluded.paused,
                         enabled = excluded.enabled,
                         validation_passed = excluded.validation_passed,
                         validation_message = excluded.validation_message,
                         data_json = excluded.data_json,
                         created_at = excluded.created_at,
                         updated_at = excluded.updated_at
                     """)) {
            ps.setString(1, state.sessionId());
            // Legacy column: Java-задача удалена, тип всегда SURVEY.
            ps.setString(2, "SURVEY");
            ps.setString(3, state.stage().name());
            ps.setString(4, state.step());
            ps.setString(5, state.expectedAction());
            ps.setString(6, state.note());
            ps.setInt(7, state.paused() ? 1 : 0);
            ps.setInt(8, state.enabled() ? 1 : 0);
            ps.setInt(9, state.validationPassed() ? 1 : 0);
            ps.setString(10, state.validationMessage());
            ps.setString(11, JSON.writeValueAsString(state.data()));
            ps.setString(12, state.createdAt().toString());
            ps.setString(13, state.updatedAt().toString());
            ps.executeUpdate();
            return state;
        } catch (Exception e) {
            throw new IllegalStateException("Не удалось сохранить состояние задачи " + state.sessionId(), e);
        }
    }

    @Override
    public synchronized List<TaskState> list() {
        List<TaskState> result = new ArrayList<>();
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement("""
                     SELECT session_id, kind, stage, step, expected_action, note, paused,
                            enabled, validation_passed, validation_message, data_json,
                            created_at, updated_at
                     FROM task_states ORDER BY updated_at DESC
                     """);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                result.add(read(rs));
            }
            return result;
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось прочитать задачи", e);
        }
    }

    @Override
    public synchronized void delete(String sessionId) {
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement(
                     "DELETE FROM task_states WHERE session_id = ?")) {
            ps.setString(1, sessionId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось удалить состояние задачи " + sessionId, e);
        }
    }

    private TaskState read(ResultSet rs) throws SQLException {
        return new TaskState(
                rs.getString("session_id"),
                TaskStage.valueOf(rs.getString("stage")),
                rs.getString("step"),
                rs.getString("expected_action"),
                rs.getString("note"),
                rs.getInt("paused") != 0,
                rs.getInt("enabled") != 0,
                rs.getInt("validation_passed") != 0,
                rs.getString("validation_message"),
                readData(rs.getString("data_json")),
                Instant.parse(rs.getString("created_at")),
                Instant.parse(rs.getString("updated_at"))
        );
    }

    private Map<String, String> readData(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return new LinkedHashMap<>(JSON.readValue(json, DATA));
        } catch (Exception e) {
            throw new IllegalStateException("Некорректные данные задачи", e);
        }
    }

    private void initSchema() {
        try (Connection c = open(); Statement st = c.createStatement()) {
            st.execute("""
                    CREATE TABLE IF NOT EXISTS task_states (
                        session_id TEXT PRIMARY KEY,
                        kind TEXT NOT NULL,
                        stage TEXT NOT NULL,
                        step TEXT NOT NULL,
                        expected_action TEXT NOT NULL,
                        note TEXT NOT NULL,
                        paused INTEGER NOT NULL DEFAULT 0,
                        enabled INTEGER NOT NULL DEFAULT 0,
                        validation_passed INTEGER NOT NULL DEFAULT 0,
                        validation_message TEXT NOT NULL DEFAULT '',
                        data_json TEXT NOT NULL,
                        created_at TEXT NOT NULL,
                        updated_at TEXT NOT NULL
                    )
                    """);
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось инициализировать таблицу задач", e);
        }
    }

    private Connection open() throws SQLException {
        return DriverManager.getConnection(url);
    }

    private static String toUrl(String dbPath) {
        if (dbPath.startsWith("jdbc:")) {
            return dbPath;
        }
        try {
            Path path = Path.of(dbPath).toAbsolutePath();
            Path parent = path.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            return "jdbc:sqlite:" + path;
        } catch (Exception e) {
            throw new IllegalArgumentException("Некорректный путь SQLite: " + dbPath, e);
        }
    }
}
