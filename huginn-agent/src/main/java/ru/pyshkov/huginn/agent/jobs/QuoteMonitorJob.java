package ru.pyshkov.huginn.agent.jobs;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.pyshkov.huginn.core.ToolResult;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Тип задачи «мониторинг котировки»: collect_quote → save_quote, затем
 * read_period за период с создания задачи. Числа сводки берутся у инструмента.
 */
public final class QuoteMonitorJob implements ScheduledJob {

    public static final String KIND = "QUOTE_MONITOR";

    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private static final ZoneId MSK = ZoneId.of("Europe/Moscow");
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("HH:mm:ss").withZone(MSK);

    @Override
    public String kind() {
        return KIND;
    }

    @Override
    public CollectOutcome collect(ScheduleTask task, ToolCaller tools, ScheduleConfig config) {
        ToolResult quote = tools.call(config.collectTool(), Map.of("pair", task.pair()));
        if (quote.error()) {
            throw new ScheduleException(quote.content());
        }
        JsonNode node = parse(quote.content());
        String last = node.path("last").asText("");
        if (last.isBlank()) {
            throw new ScheduleException("Ошибка: инструмент не вернул цену");
        }
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("scheduleId", task.id());
        arguments.put("quote", JSON.convertValue(node, Map.class));
        ToolResult saved = tools.call(config.saveTool(), arguments);
        if (saved.error()) {
            throw new ScheduleException(saved.content());
        }
        int total = parse(saved.content()).path("total").asInt();
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("pair", node.path("pair").asText(task.pair()));
        detail.put("last", last);
        detail.put("total", total);
        detail.put("retrievedAt", node.path("retrievedAt").asText(""));
        return new CollectOutcome(json(detail), total);
    }

    @Override
    public SummaryOutcome summary(ScheduleTask task, ToolCaller tools, ScheduleConfig config,
                                  int collects, int errors, Instant periodTo) {
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("scheduleId", task.id());
        arguments.put("from", task.createdAt().toString());
        arguments.put("to", periodTo.toString());
        ToolResult read = tools.call(config.readTool(), arguments);
        if (read.error()) {
            throw new ScheduleException(read.content());
        }
        JsonNode node = parse(read.content());
        int quotes = node.path("count").asInt();
        BigDecimal min = decimal(node.get("min"));
        BigDecimal max = decimal(node.get("max"));
        BigDecimal avg = decimal(node.get("avg"));
        String firstAt = text(node.path("first"), "at");
        String firstLast = text(node.path("first"), "last");
        String lastAt = text(node.path("last"), "at");
        String lastLast = text(node.path("last"), "last");

        String label = ScheduleValidation.label(task.pair());
        String period = TIME.format(task.createdAt()) + "–" + TIME.format(periodTo);
        String text;
        if (quotes == 0) {
            text = "За период " + period + " · сборов " + collects + " (ошибок " + errors
                    + ") · сохранённых замеров нет";
        } else {
            text = "За период " + period + " · сборов " + collects + " (ошибок " + errors
                    + ") · замеров " + quotes + " · " + label + " " + price(min)
                    + "–" + price(max) + ", среднее " + price(avg)
                    + " · первый " + price(firstLast) + " (" + time(firstAt) + ") · последний "
                    + price(lastLast) + " (" + time(lastAt) + ")";
        }
        ScheduleSummary summary = new ScheduleSummary(collects, errors, quotes, min, max, avg,
                firstAt, firstLast, lastAt, lastLast, task.createdAt(), periodTo, text);

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("collectCount", collects);
        detail.put("errorCount", errors);
        detail.put("quoteCount", quotes);
        detail.put("min", min);
        detail.put("max", max);
        detail.put("avg", avg);
        detail.put("periodFrom", task.createdAt().toString());
        detail.put("periodTo", periodTo.toString());
        detail.put("first", node.get("first"));
        detail.put("last", node.get("last"));
        detail.put("text", text);
        return new SummaryOutcome(summary, json(detail));
    }

    private static JsonNode parse(String text) {
        try {
            return JSON.readTree(text);
        } catch (JsonProcessingException e) {
            throw new ScheduleException("Ошибка: инструмент вернул не JSON");
        }
    }

    private static String price(BigDecimal value) {
        return value == null ? "—" : value.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static String price(String value) {
        if (value == null || value.isBlank()) {
            return "—";
        }
        try {
            return price(new BigDecimal(value));
        } catch (NumberFormatException e) {
            return value;
        }
    }

    private static String time(String value) {
        if (value == null || value.isBlank()) {
            return "—";
        }
        try {
            return TIME.format(Instant.parse(value));
        } catch (RuntimeException e) {
            return value;
        }
    }

    private static BigDecimal decimal(JsonNode node) {
        return node == null || node.isNull() ? null : new BigDecimal(node.asText());
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private static String json(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new ScheduleException("Ошибка: не удалось сформировать детали запуска");
        }
    }
}
