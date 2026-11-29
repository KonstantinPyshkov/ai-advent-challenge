package ru.pyshkov.huginn.mcp.pipeline;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Optional;

/**
 * SQLite с записями шагов. Файл лежит на named volume, поэтому записи и
 * идемпотентность переживают перезапуск приложения и контейнера.
 */
public final class StepStore {

    public static final String OK = "OK";
    public static final String EMPTY = "EMPTY";
    public static final String ERROR = "ERROR";

    private static final String COLUMNS = "step_id, process, parent_step_id, tool, idem_key, "
            + "input_json, output_json, status, can_proceed, comment, created_at, duration_ms";

    private final String url;

    public StepStore(String dbPath) {
        try {
            Path path = Path.of(dbPath).toAbsolutePath();
            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }
        } catch (Exception e) {
            throw new IllegalStateException("Не удалось создать каталог БД цепочки", e);
        }
        this.url = "jdbc:sqlite:" + dbPath;
        initSchema();
    }

    public synchronized Optional<StepRecord> findByIdem(String idemKey) {
        return find("SELECT " + COLUMNS + " FROM steps WHERE idem_key = ?", idemKey);
    }

    public synchronized Optional<StepRecord> findById(String stepId) {
        return find("SELECT " + COLUMNS + " FROM steps WHERE step_id = ?", stepId);
    }

    public synchronized void insert(StepRecord record) {
        String sql = "INSERT INTO steps (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try (Connection connection = open();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, record.stepId());
            statement.setString(2, record.process());
            statement.setString(3, record.parentStepId());
            statement.setString(4, record.tool());
            statement.setString(5, record.idemKey());
            statement.setString(6, record.inputJson());
            statement.setString(7, record.outputJson());
            statement.setString(8, record.status());
            statement.setInt(9, record.canProceed() ? 1 : 0);
            statement.setString(10, record.comment());
            statement.setString(11, record.createdAt());
            statement.setLong(12, record.durationMs());
            statement.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось сохранить шаг: " + e.getMessage(), e);
        }
    }

    /** Число записей: используется тестами идемпотентности. */
    public synchronized int count() {
        try (Connection connection = open();
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM steps")) {
            return result.next() ? result.getInt(1) : 0;
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось посчитать шаги: " + e.getMessage(), e);
        }
    }

    /** Значение из meta: версия схемы. */
    public synchronized String meta(String key) {
        try (Connection connection = open();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT value FROM meta WHERE key = ?")) {
            statement.setString(1, key);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? result.getString(1) : null;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось прочитать meta: " + e.getMessage(), e);
        }
    }

    private Optional<StepRecord> find(String sql, String value) {
        try (Connection connection = open();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, value);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? Optional.of(read(result)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось прочитать шаг: " + e.getMessage(), e);
        }
    }

    private static StepRecord read(ResultSet result) throws SQLException {
        return new StepRecord(
                result.getString(1),
                result.getString(2),
                result.getString(3),
                result.getString(4),
                result.getString(5),
                result.getString(6),
                result.getString(7),
                result.getString(8),
                result.getInt(9) != 0,
                result.getString(10),
                result.getString(11),
                result.getLong(12));
    }

    private Connection open() throws SQLException {
        Connection connection = DriverManager.getConnection(url);
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA busy_timeout = 5000");
        }
        return connection;
    }

    private void initSchema() {
        try (Connection connection = open();
             Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS steps (
                      step_id TEXT PRIMARY KEY,
                      process TEXT NOT NULL,
                      parent_step_id TEXT,
                      tool TEXT NOT NULL,
                      idem_key TEXT NOT NULL UNIQUE,
                      input_json TEXT NOT NULL,
                      output_json TEXT NOT NULL,
                      status TEXT NOT NULL,
                      can_proceed INTEGER NOT NULL,
                      comment TEXT,
                      created_at TEXT NOT NULL,
                      duration_ms INTEGER NOT NULL)
                    """);
            statement.execute("CREATE INDEX IF NOT EXISTS idx_steps_parent "
                    + "ON steps(parent_step_id)");
            statement.execute("CREATE TABLE IF NOT EXISTS meta "
                    + "(key TEXT PRIMARY KEY, value TEXT)");
            statement.execute("INSERT OR IGNORE INTO meta(key, value) "
                    + "VALUES ('schema_version', '1')");
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось создать схему БД цепочки: "
                    + e.getMessage(), e);
        }
    }
}
