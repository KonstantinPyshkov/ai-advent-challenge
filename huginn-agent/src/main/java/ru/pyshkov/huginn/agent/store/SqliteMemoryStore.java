package ru.pyshkov.huginn.agent.store;

import ru.pyshkov.huginn.core.MemoryAction;
import ru.pyshkov.huginn.core.MemoryChange;
import ru.pyshkov.huginn.core.MemoryKind;
import ru.pyshkov.huginn.core.MemoryLayer;
import ru.pyshkov.huginn.core.MemoryRecord;
import ru.pyshkov.huginn.core.MemoryStore;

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
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public final class SqliteMemoryStore implements MemoryStore {

    private final String url;

    public SqliteMemoryStore(String dbPath) {
        this.url = toUrl(dbPath);
        initSchema();
    }

    @Override
    public synchronized List<MemoryRecord> list(MemoryLayer layer, String scopeId) {
        List<MemoryRecord> result = new ArrayList<>();
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT id, layer, scope_id, key, kind, value, source, "
                             + "recorded_at, created_at, updated_at "
                             + "FROM memory_records WHERE layer = ? AND scope_id = ? "
                             + "ORDER BY updated_at DESC")) {
            ps.setString(1, layer.name());
            ps.setString(2, scopeId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(read(rs));
                }
            }
            return result;
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось прочитать память", e);
        }
    }

    @Override
    public synchronized Optional<MemoryRecord> find(MemoryLayer layer, String scopeId,
                                                    String key) {
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT id, layer, scope_id, key, kind, value, source, "
                             + "recorded_at, created_at, updated_at "
                             + "FROM memory_records WHERE layer = ? AND scope_id = ? AND key = ?")) {
            ps.setString(1, layer.name());
            ps.setString(2, scopeId);
            ps.setString(3, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(read(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось прочитать факт памяти", e);
        }
    }

    @Override
    public synchronized void apply(MemoryRecord record, MemoryChange change) {
        try (Connection c = open()) {
            c.setAutoCommit(false);
            try {
                if (record != null) {
                    upsert(c, record);
                }
                if (change != null) {
                    insertChange(c, change);
                }
                c.commit();
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось сохранить память", e);
        }
    }

    @Override
    public synchronized int clear(MemoryLayer layer, String scopeId) {
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement(
                     "DELETE FROM memory_records WHERE layer = ? AND scope_id = ?")) {
            ps.setString(1, layer.name());
            ps.setString(2, scopeId);
            return ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось очистить память", e);
        }
    }

    @Override
    public synchronized void delete(String id) {
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement(
                     "DELETE FROM memory_records WHERE id = ?")) {
            ps.setString(1, id);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось удалить запись памяти", e);
        }
    }

    @Override
    public synchronized List<MemoryChange> changes(String sessionId, int limit) {
        if (sessionId == null || sessionId.isBlank()) {
            return List.of();
        }
        int capped = Math.max(1, Math.min(limit, 500));
        List<MemoryChange> result = new ArrayList<>();
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT id, layer, session_id, scope_id, key, kind, action, "
                             + "old_value, new_value, source, recorded_at, changed_at, reason "
                             + "FROM memory_changes WHERE session_id = ? "
                             + "ORDER BY id DESC LIMIT ?")) {
            ps.setString(1, sessionId);
            ps.setInt(2, capped);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(readChange(rs));
                }
            }
            return result;
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось прочитать журнал памяти", e);
        }
    }

    @Override
    public synchronized Optional<MemoryChange> lastCleanup(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return Optional.empty();
        }
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT id, layer, session_id, scope_id, key, kind, action, "
                             + "old_value, new_value, source, recorded_at, changed_at, reason "
                             + "FROM memory_changes WHERE session_id = ? "
                             + "AND action = 'CLEAR_WORKING' ORDER BY id DESC LIMIT 1")) {
            ps.setString(1, sessionId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(readChange(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось прочитать очистку памяти", e);
        }
    }

    private void upsert(Connection c, MemoryRecord record) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO memory_records "
                        + "(id, layer, scope_id, key, kind, value, source, "
                        + "recorded_at, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                        + "ON CONFLICT(layer, scope_id, key) DO UPDATE SET "
                        + "kind = excluded.kind, value = excluded.value, "
                        + "source = excluded.source, recorded_at = excluded.recorded_at, "
                        + "updated_at = excluded.updated_at")) {
            ps.setString(1, record.id());
            ps.setString(2, record.layer().name());
            ps.setString(3, record.scopeId());
            ps.setString(4, record.key());
            ps.setString(5, record.kind().name());
            ps.setString(6, record.value());
            ps.setString(7, record.source());
            ps.setString(8, record.recordedAt().toString());
            ps.setString(9, record.createdAt().toString());
            ps.setString(10, record.updatedAt().toString());
            ps.executeUpdate();
        }
    }

    private void insertChange(Connection c, MemoryChange change) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO memory_changes "
                        + "(layer, session_id, scope_id, key, kind, action, "
                        + "old_value, new_value, source, recorded_at, changed_at, reason) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, change.layer().name());
            ps.setString(2, change.sessionId());
            ps.setString(3, change.scopeId());
            ps.setString(4, change.key());
            ps.setString(5, change.kind().name());
            ps.setString(6, change.action().name());
            ps.setString(7, change.oldValue());
            ps.setString(8, change.newValue());
            ps.setString(9, change.source());
            ps.setString(10, change.recordedAt().toString());
            ps.setString(11, change.changedAt().toString());
            ps.setString(12, change.reason());
            ps.executeUpdate();
        }
    }

    private void initSchema() {
        try (Connection c = open(); Statement st = c.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS memory_records ("
                    + "id TEXT PRIMARY KEY,"
                    + "layer TEXT NOT NULL,"
                    + "scope_id TEXT NOT NULL,"
                    + "key TEXT NOT NULL,"
                    + "kind TEXT NOT NULL,"
                    + "value TEXT NOT NULL,"
                    + "source TEXT NOT NULL,"
                    + "recorded_at TEXT NOT NULL,"
                    + "created_at TEXT NOT NULL,"
                    + "updated_at TEXT NOT NULL,"
                    + "UNIQUE(layer, scope_id, key))");
            addColumnIfMissing(c, "memory_records", "kind",
                    "TEXT NOT NULL DEFAULT 'SINGLE'");
            addColumnIfMissing(c, "memory_records", "recorded_at",
                    "TEXT NOT NULL DEFAULT ''");
            st.execute("UPDATE memory_records SET recorded_at = updated_at "
                    + "WHERE recorded_at IS NULL OR recorded_at = ''");
            st.execute("CREATE INDEX IF NOT EXISTS idx_memory_layer_scope "
                    + "ON memory_records(layer, scope_id)");
            st.execute("CREATE TABLE IF NOT EXISTS memory_changes ("
                    + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    + "layer TEXT NOT NULL,"
                    + "session_id TEXT,"
                    + "scope_id TEXT NOT NULL,"
                    + "key TEXT NOT NULL,"
                    + "kind TEXT NOT NULL,"
                    + "action TEXT NOT NULL,"
                    + "old_value TEXT,"
                    + "new_value TEXT,"
                    + "source TEXT NOT NULL,"
                    + "recorded_at TEXT NOT NULL,"
                    + "changed_at TEXT NOT NULL,"
                    + "reason TEXT)");
            st.execute("CREATE INDEX IF NOT EXISTS idx_memory_changes_session "
                    + "ON memory_changes(session_id, id)");
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось инициализировать таблицы памяти", e);
        }
    }

    private static void addColumnIfMissing(Connection c, String table, String column,
                                           String definition) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("PRAGMA table_info(" + table + ")");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                if (column.equalsIgnoreCase(rs.getString("name"))) {
                    return;
                }
            }
        }
        try (Statement st = c.createStatement()) {
            st.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
        }
    }

    private Connection open() throws SQLException {
        return DriverManager.getConnection(url);
    }

    private MemoryRecord read(ResultSet rs) throws SQLException {
        return new MemoryRecord(
                rs.getString("id"),
                MemoryLayer.valueOf(rs.getString("layer")),
                rs.getString("scope_id"),
                rs.getString("key"),
                MemoryKind.valueOf(rs.getString("kind")),
                rs.getString("value"),
                rs.getString("source"),
                Instant.parse(rs.getString("recorded_at")),
                Instant.parse(rs.getString("created_at")),
                Instant.parse(rs.getString("updated_at"))
        );
    }

    private MemoryChange readChange(ResultSet rs) throws SQLException {
        return new MemoryChange(
                rs.getLong("id"),
                MemoryLayer.valueOf(rs.getString("layer")),
                rs.getString("session_id"),
                rs.getString("scope_id"),
                rs.getString("key"),
                MemoryKind.valueOf(rs.getString("kind")),
                MemoryAction.valueOf(rs.getString("action")),
                rs.getString("old_value"),
                rs.getString("new_value"),
                rs.getString("source"),
                Instant.parse(rs.getString("recorded_at")),
                Instant.parse(rs.getString("changed_at")),
                rs.getString("reason")
        );
    }

    private static String toUrl(String dbPath) {
        if (dbPath.startsWith("jdbc:")) {
            return dbPath;
        }
        try {
            Path path = Path.of(dbPath).toAbsolutePath();
            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }
            return "jdbc:sqlite:" + path;
        } catch (Exception e) {
            throw new IllegalArgumentException("Некорректный путь SQLite", e);
        }
    }
}
