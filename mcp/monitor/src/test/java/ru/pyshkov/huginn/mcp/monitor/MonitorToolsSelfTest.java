package ru.pyshkov.huginn.mcp.monitor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;

/** Проверка инструментов: схемы, сохранение, дубликат, агрегаты и ошибки. */
public final class MonitorToolsSelfTest {

    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("monitor-tools-test");
        QuoteStore store = new QuoteStore(dir.resolve("monitor.db").toString());
        Instant at = Instant.now().truncatedTo(ChronoUnit.SECONDS).minusSeconds(120);
        QuoteSource source = pair -> new Quote(pair, "100.10", "100.0", 5, at, "kraken");
        MonitorTools tools = new MonitorTools(source, store);

        MonitorCallResult collected = tools.collect(Map.of("pair", "ETH/USD"));
        require(!collected.error(), "collect: " + collected.text());
        JsonNode quote = JSON.readTree(collected.text());
        require("ETHUSD".equals(quote.path("pair").asText()), "pair в результате");
        require("100.10".equals(quote.path("last").asText()), "last в результате");

        Map<String, Object> quoteMap = JSON.convertValue(quote, Map.class);
        MonitorCallResult first = tools.save(Map.of("scheduleId", "task-1", "quote", quoteMap));
        require(!first.error(), "save: " + first.text());
        JsonNode firstNode = JSON.readTree(first.text());
        require(firstNode.path("saved").asBoolean(), "первый замер не сохранён");
        require(firstNode.path("total").asInt() == 1, "total после первого");

        MonitorCallResult duplicate = tools.save(Map.of("scheduleId", "task-1", "quote", quoteMap));
        JsonNode duplicateNode = JSON.readTree(duplicate.text());
        require(!duplicateNode.path("saved").asBoolean(), "дубликат сохранён");
        require(duplicateNode.path("total").asInt() == 1, "total после дубликата");

        Map<String, Object> second = new LinkedHashMap<>(quoteMap);
        second.put("last", "101.20");
        second.put("retrievedAt", at.plusSeconds(10).toString());
        JsonNode secondNode = JSON.readTree(tools.save(
                Map.of("scheduleId", "task-1", "quote", second)).text());
        require(secondNode.path("total").asInt() == 2, "total после второго");

        MonitorCallResult period = tools.readPeriod(Map.of("scheduleId", "task-1"));
        JsonNode summary = JSON.readTree(period.text());
        require(summary.path("count").asInt() == 2, "count: " + summary);
        require(Math.abs(summary.path("min").asDouble() - 100.10) < 0.001, "min: " + summary);
        require(Math.abs(summary.path("max").asDouble() - 101.20) < 0.001, "max: " + summary);
        require(Math.abs(summary.path("avg").asDouble() - 100.65) < 0.001, "avg: " + summary);
        require("100.10".equals(summary.path("first").path("last").asText()), "first");
        require("101.20".equals(summary.path("last").path("last").asText()), "last");

        JsonNode one = JSON.readTree(tools.readPeriod(Map.of(
                "scheduleId", "task-1",
                "from", at.minusSeconds(1).toString(),
                "to", at.plusSeconds(5).toString())).text());
        require(one.path("count").asInt() == 1, "период вокруг первого: " + one);
        require("100.10".equals(one.path("last").path("last").asText()),
                "в периоде должен быть первый замер: " + one);

        JsonNode boundary = JSON.readTree(tools.readPeriod(Map.of(
                "scheduleId", "task-1",
                "from", at.plusMillis(1).toString(),
                "to", at.plusSeconds(20).toString())).text());
        require(boundary.path("count").asInt() == 1,
                "дробная граница from должна отсечь первый замер: " + boundary);
        require("101.20".equals(boundary.path("first").path("last").asText()),
                "дробная граница from: " + boundary);

        JsonNode later = JSON.readTree(tools.readPeriod(Map.of(
                "scheduleId", "task-1",
                "from", at.plusSeconds(5).toString(),
                "to", at.plusSeconds(15).toString())).text());
        require(later.path("count").asInt() == 1, "период вокруг второго: " + later);
        require("101.20".equals(later.path("first").path("last").asText()),
                "во втором периоде только второй замер: " + later);

        MonitorCallResult empty = tools.readPeriod(Map.of("scheduleId", "task-2"));
        require(JSON.readTree(empty.text()).path("count").asInt() == 0, "пустой период");
        require(!empty.error(), "пустой период не ошибка");

        MonitorCallResult badId = tools.readPeriod(Map.of("scheduleId", "../x"));
        require(badId.error(), "некорректный scheduleId не отклонён");
        MonitorCallResult big = tools.save(Map.of("scheduleId", "task-1", "quote",
                Map.of("pair", "ETHUSD", "last", "1", "retrievedAt", at.toString(),
                        "blob", "x".repeat(70_000))));
        require(big.error() && big.text().contains("64 КБ"), "лимит payload: " + big.text());

        QuoteSource failing = pair -> {
            throw new QuoteException("Ошибка: Kraken недоступен");
        };
        MonitorCallResult failure = new MonitorTools(failing, store)
                .collect(Map.of("pair", "ETHUSD"));
        require(failure.error() && failure.text().contains("недоступен"),
                "ошибка источника: " + failure.text());
        System.out.println("MonitorToolsSelfTest OK");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
