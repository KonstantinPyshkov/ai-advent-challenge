package ru.pyshkov.huginn.mcp.monitor;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;

/**
 * SQLite с накопленными замерами. Файл живёт на named volume, поэтому
 * переживает перезапуск приложения и контейнера.
 */
public final class QuoteStore {

    private final String url;

    public QuoteStore(String dbPath) {
        try {
            Path path = Path.of(dbPath).toAbsolutePath();
            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }
        } catch (Exception e) {
            throw new IllegalStateException("Не удалось создать каталог БД монитора", e);
        }
        this.url = "jdbc:sqlite:" + dbPath;
        initSchema();
    }

    public synchronized SaveOutcome save(String scheduleId, Quote quote) {
        String sql = """
                INSERT OR IGNORE INTO quotes
                (schedule_id, pair, last_text, last_value, volume_24h, trades_24h,
                 retrieved_at, retrieved_ms, saved_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, scheduleId);
            ps.setString(2, quote.pair());
            ps.setString(3, quote.last());
            ps.setBigDecimal(4, KrakenClient.decimal(quote.last()));
            ps.setString(5, quote.volume24h());
            ps.setInt(6, quote.trades24h());
            ps.setString(7, quote.retrievedAt().toString());
            ps.setLong(8, quote.retrievedAt().toEpochMilli());
            ps.setString(9, Instant.now().toString());
            int changed = ps.executeUpdate();
            long id = 0;
            if (changed > 0) {
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    if (keys.next()) {
                        id = keys.getLong(1);
                    }
                }
            } else {
                try (PreparedStatement find = c.prepareStatement(
                        "SELECT id FROM quotes WHERE schedule_id = ? AND pair = ? "
                                + "AND retrieved_at = ?")) {
                    find.setString(1, scheduleId);
                    find.setString(2, quote.pair());
                    find.setString(3, quote.retrievedAt().toString());
                    try (ResultSet rs = find.executeQuery()) {
                        if (rs.next()) {
                            id = rs.getLong(1);
                        }
                    }
                }
            }
            return new SaveOutcome(changed > 0, id, total(c, scheduleId), scheduleId);
        } catch (SQLException e) {
            throw new QuoteException("Ошибка: не удалось сохранить замер: " + e.getMessage());
        }
    }

    public synchronized PeriodSummary read(String scheduleId, Instant from, Instant to) {
        String where = " WHERE schedule_id = ? AND retrieved_ms >= ? AND retrieved_ms <= ?";
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT COUNT(*), MIN(last_value), MAX(last_value), AVG(last_value) "
                             + "FROM quotes" + where)) {
            ps.setString(1, scheduleId);
            ps.setLong(2, from.toEpochMilli());
            ps.setLong(3, to.toEpochMilli());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || rs.getInt(1) == 0) {
                    return PeriodSummary.empty();
                }
                int count = rs.getInt(1);
                BigDecimal min = round(rs.getDouble(2));
                BigDecimal max = round(rs.getDouble(3));
                BigDecimal avg = round(rs.getDouble(4));
                PeriodSummary.Reading first = reading(c, where, scheduleId, from, to, true);
                PeriodSummary.Reading last = reading(c, where, scheduleId, from, to, false);
                return new PeriodSummary(count, min, max, avg, first, last);
            }
        } catch (SQLException e) {
            throw new QuoteException("Ошибка: не удалось прочитать накопленное: " + e.getMessage());
        }
    }

    private static PeriodSummary.Reading reading(Connection c, String where, String scheduleId,
                                                 Instant from, Instant to, boolean first)
            throws SQLException {
        String order = first ? " ORDER BY retrieved_ms ASC LIMIT 1"
                : " ORDER BY retrieved_ms DESC LIMIT 1";
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT retrieved_at, last_text FROM quotes" + where + order)) {
            ps.setString(1, scheduleId);
            ps.setLong(2, from.toEpochMilli());
            ps.setLong(3, to.toEpochMilli());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next()
                        ? new PeriodSummary.Reading(rs.getString(1), rs.getString(2))
                        : null;
            }
        }
    }

    private static int total(Connection c, String scheduleId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COUNT(*) FROM quotes WHERE schedule_id = ?")) {
            ps.setString(1, scheduleId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    private static BigDecimal round(double value) {
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP);
    }

    private Connection open() throws SQLException {
        Connection c = DriverManager.getConnection(url);
        try (Statement st = c.createStatement()) {
            st.execute("PRAGMA busy_timeout = 5000");
        }
        return c;
    }

    private void initSchema() {
        try (Connection c = open(); Statement st = c.createStatement()) {
            st.execute("""
                    CREATE TABLE IF NOT EXISTS quotes (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        schedule_id TEXT NOT NULL,
                        pair TEXT NOT NULL,
                        last_text TEXT NOT NULL,
                        last_value REAL NOT NULL,
                        volume_24h TEXT,
                        trades_24h INTEGER,
                        retrieved_at TEXT NOT NULL,
                        retrieved_ms INTEGER NOT NULL,
                        saved_at TEXT NOT NULL,
                        UNIQUE(schedule_id, pair, retrieved_at)
                    )
                    """);
            st.execute("""
                    CREATE TABLE IF NOT EXISTS meta (
                        key TEXT PRIMARY KEY,
                        value TEXT NOT NULL
                    )
                    """);
            st.execute("INSERT OR IGNORE INTO meta(key, value) VALUES ('schema_version', '1')");
            st.execute("CREATE INDEX IF NOT EXISTS idx_quotes_period "
                    + "ON quotes(schedule_id, retrieved_ms)");
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось инициализировать SQLite монитора", e);
        }
    }
}
