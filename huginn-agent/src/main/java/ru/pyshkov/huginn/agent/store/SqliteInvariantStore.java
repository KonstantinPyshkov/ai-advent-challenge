package ru.pyshkov.huginn.agent.store;

import ru.pyshkov.huginn.core.InvariantChange;
import ru.pyshkov.huginn.core.InvariantCheck;
import ru.pyshkov.huginn.core.InvariantStore;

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

/**
 * SQLite-хранилище аудита политики. Правила сюда не пишутся: только
 * последний снимок файла, история изменений и факты блокировок.
 */
public final class SqliteInvariantStore implements InvariantStore {

    private final String url;

    public SqliteInvariantStore(String dbPath) {
        this.url = toUrl(dbPath);
        initSchema();
    }

    @Override
    public synchronized Optional<State> state(String scopeKey) {
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement("""
                     SELECT scope_key, version, json, applied_at
                     FROM invariant_state WHERE scope_key = ?
                     """)) {
            ps.setString(1, scopeKey);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(new State(
                        rs.getString("scope_key"),
                        rs.getInt("version"),
                        rs.getString("json"),
                        Instant.parse(rs.getString("applied_at"))));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось прочитать состояние инвариантов", e);
        }
    }

    @Override
    public synchronized void saveState(State state) {
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement("""
                     INSERT INTO invariant_state (scope_key, version, json, applied_at)
                     VALUES (?, ?, ?, ?)
                     ON CONFLICT(scope_key) DO UPDATE SET
                         version = excluded.version,
                         json = excluded.json,
                         applied_at = excluded.applied_at
                     """)) {
            ps.setString(1, state.scopeKey());
            ps.setInt(2, state.version());
            ps.setString(3, state.json());
            ps.setString(4, state.appliedAt().toString());
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось сохранить состояние инвариантов", e);
        }
    }

    @Override
    public synchronized void appendChange(InvariantChange change) {
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement("""
                     INSERT INTO invariant_changes
                         (scope, session_id, invariant_id, action, old_json, new_json,
                          reason, changed_at)
                     VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                     """)) {
            ps.setString(1, change.scope());
            ps.setString(2, change.sessionId());
            ps.setString(3, change.invariantId());
            ps.setString(4, change.action());
            ps.setString(5, change.oldJson());
            ps.setString(6, change.newJson());
            ps.setString(7, change.reason());
            ps.setString(8, change.changedAt().toString());
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось записать историю инвариантов", e);
        }
    }

    @Override
    public synchronized List<InvariantChange> changes(String sessionId, int limit) {
        String sql = sessionId == null
                ? """
                  SELECT id, scope, session_id, invariant_id, action, old_json, new_json,
                         reason, changed_at
                  FROM invariant_changes ORDER BY id DESC LIMIT ?
                  """
                : """
                  SELECT id, scope, session_id, invariant_id, action, old_json, new_json,
                         reason, changed_at
                  FROM invariant_changes
                  WHERE session_id IS NULL OR session_id = ?
                  ORDER BY id DESC LIMIT ?
                  """;
        List<InvariantChange> result = new ArrayList<>();
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement(sql)) {
            int index = 1;
            if (sessionId != null) {
                ps.setString(index++, sessionId);
            }
            ps.setInt(index, Math.max(1, limit));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(new InvariantChange(
                            rs.getLong("id"),
                            rs.getString("scope"),
                            rs.getString("session_id"),
                            rs.getString("invariant_id"),
                            rs.getString("action"),
                            rs.getString("old_json"),
                            rs.getString("new_json"),
                            rs.getString("reason"),
                            Instant.parse(rs.getString("changed_at"))));
                }
            }
            return result;
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось прочитать историю инвариантов", e);
        }
    }

    @Override
    public synchronized void appendCheck(InvariantCheck check) {
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement("""
                     INSERT INTO invariant_checks
                         (session_id, invariant_id, scope, checked_at, reason, answer_excerpt)
                     VALUES (?, ?, ?, ?, ?, ?)
                     """)) {
            ps.setString(1, check.sessionId());
            ps.setString(2, check.invariantId());
            ps.setString(3, check.scope());
            ps.setString(4, check.checkedAt().toString());
            ps.setString(5, check.reason());
            ps.setString(6, check.answerExcerpt());
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось записать блокировку инварианта", e);
        }
    }

    @Override
    public synchronized List<InvariantCheck> checks(String sessionId, int limit) {
        List<InvariantCheck> result = new ArrayList<>();
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement("""
                     SELECT id, session_id, invariant_id, scope, checked_at, reason,
                            answer_excerpt
                     FROM invariant_checks
                     WHERE session_id = ?
                     ORDER BY id DESC LIMIT ?
                     """)) {
            ps.setString(1, sessionId);
            ps.setInt(2, Math.max(1, limit));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(new InvariantCheck(
                            rs.getLong("id"),
                            rs.getString("session_id"),
                            rs.getString("invariant_id"),
                            rs.getString("scope"),
                            Instant.parse(rs.getString("checked_at")),
                            rs.getString("reason"),
                            rs.getString("answer_excerpt")));
                }
            }
            return result;
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось прочитать блокировки инвариантов", e);
        }
    }

    @Override
    public synchronized int checkCount(String sessionId) {
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT COUNT(*) FROM invariant_checks WHERE session_id = ?")) {
            ps.setString(1, sessionId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось посчитать блокировки инвариантов", e);
        }
    }

    @Override
    public synchronized void deleteSession(String sessionId) {
        try (Connection c = open()) {
            try (PreparedStatement checks = c.prepareStatement(
                    "DELETE FROM invariant_checks WHERE session_id = ?")) {
                checks.setString(1, sessionId);
                checks.executeUpdate();
            }
            // История изменений остаётся аудитом и после удаления чата.
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось удалить блокировки инвариантов", e);
        }
    }

    private void initSchema() {
        try (Connection c = open(); Statement st = c.createStatement()) {
            st.execute("""
                    CREATE TABLE IF NOT EXISTS invariant_state (
                        scope_key TEXT PRIMARY KEY,
                        version INTEGER NOT NULL,
                        json TEXT NOT NULL,
                        applied_at TEXT NOT NULL
                    )
                    """);
            st.execute("""
                    CREATE TABLE IF NOT EXISTS invariant_changes (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        scope TEXT NOT NULL,
                        session_id TEXT,
                        invariant_id TEXT,
                        action TEXT NOT NULL,
                        old_json TEXT,
                        new_json TEXT,
                        reason TEXT NOT NULL,
                        changed_at TEXT NOT NULL
                    )
                    """);
            st.execute("""
                    CREATE TABLE IF NOT EXISTS invariant_checks (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        session_id TEXT NOT NULL,
                        invariant_id TEXT NOT NULL,
                        scope TEXT NOT NULL,
                        checked_at TEXT NOT NULL,
                        reason TEXT NOT NULL,
                        answer_excerpt TEXT NOT NULL
                    )
                    """);
            st.execute("""
                    CREATE INDEX IF NOT EXISTS idx_invariant_changes_session
                    ON invariant_changes(session_id, id)
                    """);
            st.execute("""
                    CREATE INDEX IF NOT EXISTS idx_invariant_checks_session
                    ON invariant_checks(session_id, id)
                    """);
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось инициализировать таблицы инвариантов", e);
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
