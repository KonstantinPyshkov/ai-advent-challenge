package ru.pyshkov.huginn.agent.store;

import ru.pyshkov.huginn.core.ProfileStore;
import ru.pyshkov.huginn.core.UserProfile;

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

public final class SqliteProfileStore implements ProfileStore {

    private final String url;

    public SqliteProfileStore(String dbPath) {
        this.url = toUrl(dbPath);
        initSchema();
    }

    @Override
    public synchronized List<UserProfile> list() {
        List<UserProfile> result = new ArrayList<>();
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT * FROM user_profiles ORDER BY active DESC, updated_at DESC");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                result.add(read(rs));
            }
            return result;
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось прочитать профили", e);
        }
    }

    @Override
    public synchronized Optional<UserProfile> find(String id) {
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement("SELECT * FROM user_profiles WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(read(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось прочитать профиль", e);
        }
    }

    @Override
    public synchronized Optional<UserProfile> active() {
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT * FROM user_profiles WHERE active = 1 LIMIT 1");
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? Optional.of(read(rs)) : Optional.empty();
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось прочитать активный профиль", e);
        }
    }

    @Override
    public synchronized UserProfile save(UserProfile profile) {
        Instant now = Instant.now();
        Instant created = profile.createdAt() == null ? now : profile.createdAt();
        String id = profile.id() == null || profile.id().isBlank()
                ? UUID.randomUUID().toString() : profile.id();
        boolean active = profile.active();
        try (Connection c = open()) {
            if (active) {
                try (PreparedStatement clear = c.prepareStatement(
                        "UPDATE user_profiles SET active = 0")) {
                    clear.executeUpdate();
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO user_profiles "
                            + "(id, name, style, format, tone, constraints, preferences, auto_update, active, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                            + "ON CONFLICT(id) DO UPDATE SET "
                            + "name = excluded.name, style = excluded.style, format = excluded.format, "
                            + "tone = excluded.tone, constraints = excluded.constraints, "
                            + "preferences = excluded.preferences, auto_update = excluded.auto_update, "
                            + "active = excluded.active, updated_at = excluded.updated_at")) {
                ps.setString(1, id);
                ps.setString(2, profile.name());
                ps.setString(3, profile.style());
                ps.setString(4, profile.format());
                ps.setString(5, profile.tone());
                ps.setString(6, profile.constraints());
                ps.setString(7, profile.preferences());
                ps.setInt(8, profile.autoUpdate() ? 1 : 0);
                ps.setInt(9, active ? 1 : 0);
                ps.setString(10, created.toString());
                ps.setString(11, now.toString());
                ps.executeUpdate();
            }
            if (active) {
                return find(id).orElseThrow();
            }
            return new UserProfile(id, profile.name(), profile.style(), profile.format(),
                    profile.tone(), profile.constraints(), profile.preferences(),
                    profile.autoUpdate(), false, created, now);
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось сохранить профиль", e);
        }
    }

    @Override
    public synchronized void activate(String id) {
        if (find(id).isEmpty()) {
            throw new IllegalArgumentException("Профиль не найден");
        }
        try (Connection c = open()) {
            try (PreparedStatement clear = c.prepareStatement(
                    "UPDATE user_profiles SET active = 0")) {
                clear.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE user_profiles SET active = 1, updated_at = ? WHERE id = ?")) {
                ps.setString(1, Instant.now().toString());
                ps.setString(2, id);
                ps.executeUpdate();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось активировать профиль", e);
        }
    }

    @Override
    public synchronized void delete(String id) {
        if (find(id).map(UserProfile::active).orElse(false)) {
            throw new IllegalArgumentException("Нельзя удалить активный профиль");
        }
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement("DELETE FROM user_profiles WHERE id = ?")) {
            ps.setString(1, id);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось удалить профиль", e);
        }
    }

    private void initSchema() {
        try (Connection c = open(); Statement st = c.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS user_profiles ("
                    + "id TEXT PRIMARY KEY,"
                    + "name TEXT NOT NULL,"
                    + "style TEXT,"
                    + "format TEXT,"
                    + "tone TEXT,"
                    + "constraints TEXT,"
                    + "preferences TEXT,"
                    + "auto_update INTEGER NOT NULL DEFAULT 1,"
                    + "active INTEGER NOT NULL DEFAULT 0,"
                    + "created_at TEXT NOT NULL,"
                    + "updated_at TEXT NOT NULL)");
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось инициализировать таблицу профилей", e);
        }
    }

    private Connection open() throws SQLException {
        return DriverManager.getConnection(url);
    }

    private UserProfile read(ResultSet rs) throws SQLException {
        return new UserProfile(
                rs.getString("id"),
                rs.getString("name"),
                rs.getString("style"),
                rs.getString("format"),
                rs.getString("tone"),
                rs.getString("constraints"),
                rs.getString("preferences"),
                rs.getInt("auto_update") == 1,
                rs.getInt("active") == 1,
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
