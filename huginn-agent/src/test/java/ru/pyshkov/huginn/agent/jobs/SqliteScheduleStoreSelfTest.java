package ru.pyshkov.huginn.agent.jobs;

import ru.pyshkov.huginn.agent.store.SqliteScheduleStore;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Проверка хранения задач, журнала, счётчиков и обрезки журнала. */
public final class SqliteScheduleStoreSelfTest {

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("schedule-store-test");
        String db = dir.resolve("huginn.db").toString();
        SqliteScheduleStore store = new SqliteScheduleStore(db);
        Instant now = Instant.parse("2026-11-29T13:00:00Z");
        ScheduleTask task = store.create(new ScheduleTask(UUID.randomUUID().toString(),
                "ETH/USD", QuoteMonitorJob.KIND, "ETHUSD", 8, 24, true, 0, 0, 0, now));

        require(store.list().size() == 1, "задача не сохранилась");
        require(store.find(task.id()).isPresent(), "задача не найдена");
        require(store.find("missing").isEmpty(), "чужая задача найдена");

        store.addRun(task.id(), RunKind.COLLECT, now, now.plusSeconds(1),
                RunStatus.OK, "collect_quote", "{\"last\":\"100\"}");
        store.addRun(task.id(), RunKind.COLLECT, now, now.plusSeconds(2),
                RunStatus.ERROR, "collect_quote", "{\"error\":\"нет связи\"}");
        store.addRun(task.id(), RunKind.SUMMARY, now, now.plusSeconds(3),
                RunStatus.OK, "read_period", "{\"quoteCount\":1}");

        ScheduleTask after = store.find(task.id()).orElseThrow();
        require(after.collectCount() == 2, "сборов: " + after.collectCount());
        require(after.errorCount() == 1, "ошибок: " + after.errorCount());
        require(after.summaryCount() == 1, "сводок: " + after.summaryCount());
        require(store.runs(task.id(), 10).size() == 3, "журнал неполный");
        require(store.lastRun(task.id()).orElseThrow().status() == RunStatus.OK,
                "последний запуск не сводка/сбор");
        require(store.lastSummary(task.id()).orElseThrow().kind() == RunKind.SUMMARY,
                "последняя сводка не найдена");

        for (int index = 0; index < 220; index++) {
            store.addRun(task.id(), RunKind.COLLECT, now, now.plusSeconds(10 + index),
                    RunStatus.OK, "collect_quote", "{}");
        }
        List<ScheduleRun> runs = store.runs(task.id(), 500);
        require(runs.size() == 200, "обрезка журнала: " + runs.size());
        ScheduleTask pruned = store.find(task.id()).orElseThrow();
        require(pruned.collectCount() == 222, "счётчик после обрезки: "
                + pruned.collectCount());
        require(pruned.errorCount() == 1, "ошибки после обрезки: " + pruned.errorCount());

        require("1".equals(meta(db)), "schedule_meta: " + meta(db));
        store.delete(task.id());
        require(store.list().isEmpty(), "задача не удалена");
        require(store.runs(task.id(), 10).isEmpty(), "журнал не удалён каскадом");
        System.out.println("SqliteScheduleStoreSelfTest OK");
    }

    private static String meta(String db) throws Exception {
        try (java.sql.Connection c = java.sql.DriverManager.getConnection("jdbc:sqlite:" + db);
             java.sql.Statement st = c.createStatement();
             java.sql.ResultSet rs = st.executeQuery(
                     "SELECT value FROM schedule_meta WHERE key = 'schema_version'")) {
            return rs.next() ? rs.getString(1) : "";
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
