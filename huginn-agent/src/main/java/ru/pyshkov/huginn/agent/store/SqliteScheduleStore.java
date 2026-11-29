package ru.pyshkov.huginn.agent.store;

import ru.pyshkov.huginn.agent.jobs.RunKind;
import ru.pyshkov.huginn.agent.jobs.RunStatus;
import ru.pyshkov.huginn.agent.jobs.ScheduleRun;
import ru.pyshkov.huginn.agent.jobs.ScheduleStore;
import ru.pyshkov.huginn.agent.jobs.ScheduleTask;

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
 * SQLite-адаптер планировщика: задачи, журнал запусков и накопительные
 * счётчики. Журнал обрезается до 200 записей на задачу.
 */
public final class SqliteScheduleStore implements ScheduleStore {

    private static final int KEEP_RUNS = 200;

    private final String url;

    public SqliteScheduleStore(String dbPath) {
        this.url = "jdbc:sqlite:" + dbPath;
        initSchema();
    }

    @Override
    public synchronized List<ScheduleTask> list() {
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement(selectTasks() + " ORDER BY created_at");
             ResultSet rs = ps.executeQuery()) {
            List<ScheduleTask> result = new ArrayList<>();
            while (rs.next()) {
                result.add(task(rs));
            }
            return result;
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось прочитать задачи планировщика", e);
        }
    }

    @Override
    public synchronized Optional<ScheduleTask> find(String id) {
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement(selectTasks() + " WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(task(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось прочитать задачу " + id, e);
        }
    }

    @Override
    public synchronized ScheduleTask create(ScheduleTask task) {
        String sql = """
                INSERT INTO schedules(id, title, kind, pair, collect_interval_seconds,
                    summary_interval_seconds, enabled, collect_count, error_count,
                    summary_count, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (Connection c = open(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, task.id());
            ps.setString(2, task.title());
            ps.setString(3, task.kind());
            ps.setString(4, task.pair());
            ps.setInt(5, task.collectIntervalSeconds());
            ps.setInt(6, task.summaryIntervalSeconds());
            ps.setInt(7, task.enabled() ? 1 : 0);
            ps.setInt(8, task.collectCount());
            ps.setInt(9, task.errorCount());
            ps.setInt(10, task.summaryCount());
            ps.setString(11, task.createdAt().toString());
            ps.setString(12, task.createdAt().toString());
            ps.executeUpdate();
            return task;
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось сохранить задачу планировщика", e);
        }
    }

    @Override
    public synchronized void delete(String id) {
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement("DELETE FROM schedules WHERE id = ?")) {
            ps.setString(1, id);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось удалить задачу " + id, e);
        }
    }

    @Override
    public synchronized ScheduleRun addRun(String scheduleId, RunKind kind, Instant startedAt,
                                           Instant finishedAt, RunStatus status,
                                           String toolName, String detailJson) {
        try (Connection c = open()) {
            c.setAutoCommit(false);
            try {
                long id;
                try (PreparedStatement ps = c.prepareStatement("""
                        INSERT INTO schedule_runs(schedule_id, kind, started_at, finished_at,
                            status, tool_name, detail_json)
                        VALUES (?, ?, ?, ?, ?, ?, ?)
                        """, Statement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, scheduleId);
                    ps.setString(2, kind.name());
                    ps.setString(3, startedAt.toString());
                    ps.setString(4, finishedAt.toString());
                    ps.setString(5, status.name());
                    ps.setString(6, toolName);
                    ps.setString(7, detailJson);
                    ps.executeUpdate();
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        id = keys.next() ? keys.getLong(1) : 0;
                    }
                }
                if (kind == RunKind.COLLECT) {
                    try (PreparedStatement ps = c.prepareStatement("""
                            UPDATE schedules SET collect_count = collect_count + 1,
                                error_count = error_count + ? WHERE id = ?""")) {
                        ps.setInt(1, status == RunStatus.ERROR ? 1 : 0);
                        ps.setString(2, scheduleId);
                        ps.executeUpdate();
                    }
                } else {
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE schedules SET summary_count = summary_count + 1 WHERE id = ?")) {
                        ps.setString(1, scheduleId);
                        ps.executeUpdate();
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("""
                        DELETE FROM schedule_runs WHERE schedule_id = ? AND id NOT IN
                        (SELECT id FROM schedule_runs WHERE schedule_id = ?
                         ORDER BY id DESC LIMIT ?)""")) {
                    ps.setString(1, scheduleId);
                    ps.setString(2, scheduleId);
                    ps.setInt(3, KEEP_RUNS);
                    ps.executeUpdate();
                }
                c.commit();
                return new ScheduleRun(id, scheduleId, kind, startedAt, finishedAt, status,
                        toolName, detailJson);
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось записать запуск планировщика", e);
        }
    }

    @Override
    public synchronized List<ScheduleRun> runs(String scheduleId, int limit) {
        String sql = "SELECT id, schedule_id, kind, started_at, finished_at, status, "
                + "tool_name, detail_json FROM schedule_runs WHERE schedule_id = ? "
                + "ORDER BY id DESC LIMIT ?";
        try (Connection c = open(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, scheduleId);
            ps.setInt(2, Math.max(1, Math.min(limit, KEEP_RUNS)));
            try (ResultSet rs = ps.executeQuery()) {
                List<ScheduleRun> result = new ArrayList<>();
                while (rs.next()) {
                    result.add(run(rs));
                }
                return result;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось прочитать журнал планировщика", e);
        }
    }

    @Override
    public synchronized Optional<ScheduleRun> lastRun(String scheduleId) {
        return one(scheduleId, " ORDER BY id DESC LIMIT 1");
    }

    @Override
    public synchronized Optional<ScheduleRun> lastSummary(String scheduleId) {
        return one(scheduleId, " AND kind = 'SUMMARY' ORDER BY id DESC LIMIT 1");
    }

    private Optional<ScheduleRun> one(String scheduleId, String tail) {
        String sql = "SELECT id, schedule_id, kind, started_at, finished_at, status, "
                + "tool_name, detail_json FROM schedule_runs WHERE schedule_id = ?" + tail;
        try (Connection c = open(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, scheduleId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(run(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось прочитать последний запуск", e);
        }
    }

    private static String selectTasks() {
        return "SELECT id, title, kind, pair, collect_interval_seconds, "
                + "summary_interval_seconds, enabled, collect_count, error_count, "
                + "summary_count, created_at FROM schedules";
    }

    private static ScheduleTask task(ResultSet rs) throws SQLException {
        return new ScheduleTask(
                rs.getString("id"),
                rs.getString("title"),
                rs.getString("kind"),
                rs.getString("pair"),
                rs.getInt("collect_interval_seconds"),
                rs.getInt("summary_interval_seconds"),
                rs.getInt("enabled") == 1,
                rs.getInt("collect_count"),
                rs.getInt("error_count"),
                rs.getInt("summary_count"),
                Instant.parse(rs.getString("created_at")));
    }

    private static ScheduleRun run(ResultSet rs) throws SQLException {
        return new ScheduleRun(
                rs.getLong("id"),
                rs.getString("schedule_id"),
                RunKind.valueOf(rs.getString("kind")),
                Instant.parse(rs.getString("started_at")),
                Instant.parse(rs.getString("finished_at")),
                RunStatus.valueOf(rs.getString("status")),
                rs.getString("tool_name"),
                rs.getString("detail_json"));
    }

    private Connection open() throws SQLException {
        Connection c = DriverManager.getConnection(url);
        try (Statement st = c.createStatement()) {
            st.execute("PRAGMA foreign_keys = ON");
            st.execute("PRAGMA busy_timeout = 5000");
        }
        return c;
    }

    private void initSchema() {
        try (Connection c = open(); Statement st = c.createStatement()) {
            st.execute("""
                    CREATE TABLE IF NOT EXISTS schedules (
                        id TEXT PRIMARY KEY,
                        title TEXT NOT NULL,
                        kind TEXT NOT NULL,
                        pair TEXT NOT NULL,
                        collect_interval_seconds INTEGER NOT NULL,
                        summary_interval_seconds INTEGER NOT NULL,
                        enabled INTEGER NOT NULL,
                        collect_count INTEGER NOT NULL DEFAULT 0,
                        error_count INTEGER NOT NULL DEFAULT 0,
                        summary_count INTEGER NOT NULL DEFAULT 0,
                        created_at TEXT NOT NULL,
                        updated_at TEXT NOT NULL
                    )
                    """);
            st.execute("""
                    CREATE TABLE IF NOT EXISTS schedule_runs (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        schedule_id TEXT NOT NULL,
                        kind TEXT NOT NULL,
                        started_at TEXT NOT NULL,
                        finished_at TEXT NOT NULL,
                        status TEXT NOT NULL,
                        tool_name TEXT,
                        detail_json TEXT,
                        FOREIGN KEY(schedule_id) REFERENCES schedules(id) ON DELETE CASCADE
                    )
                    """);
            st.execute("""
                    CREATE TABLE IF NOT EXISTS schedule_meta (
                        key TEXT PRIMARY KEY,
                        value TEXT NOT NULL
                    )
                    """);
            st.execute("INSERT OR IGNORE INTO schedule_meta(key, value) "
                    + "VALUES ('schema_version', '1')");
            st.execute("CREATE INDEX IF NOT EXISTS idx_schedule_runs_task "
                    + "ON schedule_runs(schedule_id, id)");
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось инициализировать SQLite планировщика", e);
        }
    }
}
