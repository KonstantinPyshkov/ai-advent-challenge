package ru.pyshkov.huginn.mcp.travel;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * SQLite с прошлыми поездками. Файл лежит на named volume, поэтому история
 * переживает перезапуск приложения и контейнера. При первом запуске таблица
 * заполняется тремя поездками в Сочи.
 */
public final class TripStore {

    private final String url;

    public TripStore(String dbPath) {
        try {
            Path path = Path.of(dbPath).toAbsolutePath();
            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }
        } catch (Exception e) {
            throw new TravelException("Ошибка: не удалось создать каталог БД поездок");
        }
        this.url = "jdbc:sqlite:" + dbPath;
        initSchema();
    }

    public synchronized TripSummary read(String destination) {
        String target = destination == null || destination.isBlank()
                ? "Сочи" : destination.strip();
        String sql = """
                SELECT year, distance_km, fuel_rub, lodging_rub, food_rub, total_rub, note
                FROM trips WHERE destination = ? ORDER BY year ASC
                """;
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, target);
            try (ResultSet rs = ps.executeQuery()) {
                java.util.List<Trip> trips = new java.util.ArrayList<>();
                long sum = 0;
                while (rs.next()) {
                    Trip trip = new Trip(
                            rs.getInt("year"),
                            rs.getInt("distance_km"),
                            rs.getInt("fuel_rub"),
                            rs.getInt("lodging_rub"),
                            rs.getInt("food_rub"),
                            rs.getInt("total_rub"),
                            rs.getString("note"));
                    trips.add(trip);
                    sum += trip.totalRub();
                }
                Integer average = trips.isEmpty()
                        ? null : Math.round((float) sum / trips.size());
                return new TripSummary(target, trips.size(), average, trips);
            }
        } catch (SQLException e) {
            throw new TravelException("Ошибка: не удалось прочитать прошлые поездки: "
                    + e.getMessage());
        }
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
                    CREATE TABLE IF NOT EXISTS trips (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        destination TEXT NOT NULL,
                        year INTEGER NOT NULL,
                        distance_km INTEGER NOT NULL,
                        fuel_rub INTEGER NOT NULL,
                        lodging_rub INTEGER NOT NULL,
                        food_rub INTEGER NOT NULL,
                        total_rub INTEGER NOT NULL,
                        note TEXT,
                        UNIQUE(destination, year)
                    )
                    """);
            st.execute("""
                    CREATE TABLE IF NOT EXISTS meta (
                        key TEXT PRIMARY KEY,
                        value TEXT NOT NULL
                    )
                    """);
            st.execute("INSERT OR IGNORE INTO meta(key, value) VALUES ('schema_version', '1')");
            seed(c);
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось инициализировать SQLite поездок", e);
        }
    }

    private static void seed(Connection c) throws SQLException {
        try (PreparedStatement count = c.prepareStatement(
                "SELECT COUNT(*) FROM trips WHERE destination = 'Сочи'");
             ResultSet rs = count.executeQuery()) {
            if (rs.next() && rs.getInt(1) > 0) {
                return;
            }
        }
        String sql = """
                INSERT OR IGNORE INTO trips
                (destination, year, distance_km, fuel_rub, lodging_rub, food_rub,
                 total_rub, note)
                VALUES ('Сочи', ?, 1540, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            insert(ps, 2023, 9_000, 20_000, 9_000, 38_000, "первая поездка");
            insert(ps, 2024, 9_800, 24_000, 10_200, 44_000, "поездка с запасом");
            insert(ps, 2025, 10_010, 28_000, 12_990, 51_000, "последняя поездка");
        }
    }

    private static void insert(PreparedStatement ps, int year, int fuel, int lodging,
                               int food, int total, String note) throws SQLException {
        ps.setInt(1, year);
        ps.setInt(2, fuel);
        ps.setInt(3, lodging);
        ps.setInt(4, food);
        ps.setInt(5, total);
        ps.setString(6, note);
        ps.executeUpdate();
    }
}
