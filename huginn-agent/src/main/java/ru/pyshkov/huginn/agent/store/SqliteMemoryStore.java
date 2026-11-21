package ru.pyshkov.huginn.agent.store;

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
                     "SELECT id, layer, scope_id, key, value, source, created_at, updated_at "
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
    public synchronized MemoryRecord upsert(MemoryLayer layer, String scopeId,
                                            String key, String value, String source) {
        Instant now = Instant.now();
        try (Connection c = open()) {
            String id;
            try (PreparedStatement find = c.prepareStatement(
                    "SELECT id FROM memory_records WHERE layer = ? AND scope_id = ? AND key = ?")) {
                find.setString(1, layer.name());
                find.setString(2, scopeId);
                find.setString(3, key);
                try (ResultSet rs = find.executeQuery()) {
                    id = rs.next() ? rs.getString("id") : UUID.randomUUID().toString();
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO memory_records "
                            + "(id, layer, scope_id, key, value, source, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?) "
                            + "ON CONFLICT(layer, scope_id, key) DO UPDATE SET "
                            + "value = excluded.value, source = excluded.source, "
                            + "updated_at = excluded.updated_at")) {
                ps.setString(1, id);
                ps.setString(2, layer.name());
                ps.setString(3, scopeId);
                ps.setString(4, key);
                ps.setString(5, value);
                ps.setString(6, source);
                ps.setString(7, now.toString());
                ps.setString(8, now.toString());
                ps.executeUpdate();
            }
            try (PreparedStatement read = c.prepareStatement(
                    "SELECT id, layer, scope_id, key, value, source, created_at, updated_at "
                            + "FROM memory_records WHERE layer = ? AND scope_id = ? AND key = ?")) {
                read.setString(1, layer.name());
                read.setString(2, scopeId);
                read.setString(3, key);
                try (ResultSet rs = read.executeQuery()) {
                    if (rs.next()) {
                        return read(rs);
                    }
                }
            }
            return new MemoryRecord(id, layer, scopeId, key, value, source, now, now);
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось сохранить память", e);
        }
    }

    @Override
    public synchronized void clear(MemoryLayer layer, String scopeId) {
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement(
                     "DELETE FROM memory_records WHERE layer = ? AND scope_id = ?")) {
            ps.setString(1, layer.name());
            ps.setString(2, scopeId);
            ps.executeUpdate();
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

    private void initSchema() {
        try (Connection c = open(); Statement st = c.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS memory_records ("
                    + "id TEXT PRIMARY KEY,"
                    + "layer TEXT NOT NULL,"
                    + "scope_id TEXT NOT NULL,"
                    + "key TEXT NOT NULL,"
                    + "value TEXT NOT NULL,"
                    + "source TEXT NOT NULL,"
                    + "created_at TEXT NOT NULL,"
                    + "updated_at TEXT NOT NULL,"
                    + "UNIQUE(layer, scope_id, key))");
            st.execute("CREATE INDEX IF NOT EXISTS idx_memory_layer_scope "
                    + "ON memory_records(layer, scope_id)");
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось инициализировать таблицу памяти", e);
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
                rs.getString("value"),
                rs.getString("source"),
                Instant.parse(rs.getString("created_at")),
                Instant.parse(rs.getString("updated_at"))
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
