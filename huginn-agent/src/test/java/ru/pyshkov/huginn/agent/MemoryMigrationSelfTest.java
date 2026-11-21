package ru.pyshkov.huginn.agent;

import ru.pyshkov.huginn.agent.runtime.MemoryPolicy;
import ru.pyshkov.huginn.agent.runtime.MemoryService;
import ru.pyshkov.huginn.agent.store.SqliteMemoryStore;
import ru.pyshkov.huginn.core.MemoryChange;
import ru.pyshkov.huginn.core.MemoryKind;
import ru.pyshkov.huginn.core.MemoryLayer;
import ru.pyshkov.huginn.core.MemoryRecord;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

/** Старая БД Дня 14 без kind/recorded_at и legacy LIST строкой. */
public final class MemoryMigrationSelfTest {

    public static void main(String[] args) throws Exception {
        Path db = Files.createTempFile("huginn-memory-migration-", ".db");
        try {
            createOldSchema(db);
            SqliteMemoryStore store = new SqliteMemoryStore(db.toString());
            MemoryRecord migrated = store.find(MemoryLayer.LONG_TERM,
                    MemoryService.USER_SCOPE, "срок").orElseThrow();
            require(migrated.kind() == MemoryKind.SINGLE, "old row becomes SINGLE");
            require(migrated.recordedAt().equals(
                    Instant.parse("2026-11-21T10:00:00Z")), "recorded_at from updated_at");

            Instant at = Instant.parse("2026-11-21T12:00:00Z");
            store.apply(new MemoryRecord("legacy-list", MemoryLayer.LONG_TERM,
                            MemoryService.USER_SCOPE, "принятые решения", MemoryKind.LIST,
                            "SQLite", "manual", at, at, at),
                    new MemoryChange(0, MemoryLayer.LONG_TERM, "s1",
                            MemoryService.USER_SCOPE, "принятые решения", MemoryKind.LIST,
                            ru.pyshkov.huginn.core.MemoryAction.CREATE, null, "SQLite",
                            "manual", at, at, "legacy"));

            MemoryService memory = new MemoryService(store, MemoryPolicy.defaults(),
                    Clock.fixed(at, ZoneOffset.UTC));
            memory.applyExtracted("s1", Map.of("принятые решения", List.of("пилот")),
                    at.plusSeconds(60), null);
            MemoryRecord list = store.find(MemoryLayer.LONG_TERM, MemoryService.USER_SCOPE,
                    "принятые решения").orElseThrow();
            require(MemoryService.items(list.value(), list.recordedAt()).size() == 2,
                    "legacy list string read as item");

            System.out.println("MemoryMigrationSelfTest OK");
        } finally {
            Files.deleteIfExists(db);
        }
    }

    private static void createOldSchema(Path db) throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement st = c.createStatement()) {
            st.execute("CREATE TABLE memory_records ("
                    + "id TEXT PRIMARY KEY,"
                    + "layer TEXT NOT NULL,"
                    + "scope_id TEXT NOT NULL,"
                    + "key TEXT NOT NULL,"
                    + "value TEXT NOT NULL,"
                    + "source TEXT NOT NULL,"
                    + "created_at TEXT NOT NULL,"
                    + "updated_at TEXT NOT NULL,"
                    + "UNIQUE(layer, scope_id, key))");
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO memory_records "
                            + "(id, layer, scope_id, key, value, source, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
                ps.setString(1, "old-1");
                ps.setString(2, "LONG_TERM");
                ps.setString(3, MemoryService.USER_SCOPE);
                ps.setString(4, "срок");
                ps.setString(5, "20 ноября");
                ps.setString(6, "manual");
                ps.setString(7, "2026-11-21T10:00:00Z");
                ps.setString(8, "2026-11-21T10:00:00Z");
                ps.executeUpdate();
            }
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
