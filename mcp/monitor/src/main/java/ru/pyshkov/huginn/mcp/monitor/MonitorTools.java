package ru.pyshkov.huginn.mcp.monitor;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Три инструмента планировщика: получение котировки, сохранение замера и
 * чтение агрегата за период. Любая проблема — результат с isError.
 */
public final class MonitorTools {

    public static final String COLLECT = "collect_quote";
    public static final String SAVE = "save_quote";
    public static final String READ = "read_period";

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_PAYLOAD = 64 * 1024;

    private final QuoteSource source;
    private final QuoteStore store;

    public MonitorTools(QuoteSource source, QuoteStore store) {
        this.source = source;
        this.store = store;
    }

    public MonitorCallResult collect(Map<String, Object> arguments) {
        try {
            String pair = KrakenClient.canonicalPair(text(arguments, "pair", "ETHUSD"));
            Quote quote = source.fetch(pair);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("pair", quote.pair());
            result.put("last", quote.last());
            result.put("volume24h", quote.volume24h());
            result.put("trades24h", quote.trades24h());
            result.put("retrievedAt", quote.retrievedAt().toString());
            result.put("source", quote.source());
            return ok(json(result));
        } catch (QuoteException e) {
            return new MonitorCallResult(e.getMessage(), true);
        } catch (RuntimeException e) {
            return new MonitorCallResult("Ошибка: " + message(e), true);
        }
    }

    public MonitorCallResult save(Map<String, Object> arguments) {
        try {
            if (json(arguments).length() > MAX_PAYLOAD) {
                throw new QuoteException("Ошибка: замер больше 64 КБ");
            }
            String scheduleId = scheduleId(arguments);
            Object raw = arguments == null ? null : arguments.get("quote");
            if (!(raw instanceof Map<?, ?> quoteMap)) {
                throw new QuoteException("Ошибка: параметр quote обязателен и должен быть объектом");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> quote = (Map<String, Object>) quoteMap;
            String pair = KrakenClient.canonicalPair(text(quote, "pair", null));
            String last = text(quote, "last", null);
            KrakenClient.decimal(last);
            Instant retrievedAt = instant(text(quote, "retrievedAt", null));
            String volume = optionalText(quote, "volume24h");
            int trades = integer(quote.get("trades24h"));
            SaveOutcome outcome = store.save(scheduleId, new Quote(
                    pair, last, volume, trades, retrievedAt, "kraken"));
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("saved", outcome.saved());
            result.put("id", outcome.id());
            result.put("total", outcome.total());
            result.put("scheduleId", outcome.scheduleId());
            return ok(json(result));
        } catch (QuoteException e) {
            return new MonitorCallResult(e.getMessage(), true);
        } catch (RuntimeException e) {
            return new MonitorCallResult("Ошибка: " + message(e), true);
        }
    }

    public MonitorCallResult readPeriod(Map<String, Object> arguments) {
        try {
            String scheduleId = scheduleId(arguments);
            Instant from = optionalInstant(arguments, "from", Instant.EPOCH);
            Instant to = optionalInstant(arguments, "to", Instant.now());
            if (from.isAfter(to)) {
                throw new QuoteException("Ошибка: параметр from позже to");
            }
            PeriodSummary summary = store.read(scheduleId, from, to);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("scheduleId", scheduleId);
            result.put("count", summary.count());
            result.put("min", summary.min());
            result.put("max", summary.max());
            result.put("avg", summary.avg());
            result.put("first", reading(summary.first()));
            result.put("last", reading(summary.last()));
            return ok(json(result));
        } catch (QuoteException e) {
            return new MonitorCallResult(e.getMessage(), true);
        } catch (RuntimeException e) {
            return new MonitorCallResult("Ошибка: " + message(e), true);
        }
    }

    private static Map<String, Object> reading(PeriodSummary.Reading reading) {
        if (reading == null) {
            return null;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("at", reading.at());
        result.put("last", reading.last());
        return result;
    }

    private static String scheduleId(Map<String, Object> arguments) {
        String value = text(arguments, "scheduleId", null);
        if (value == null || !value.strip().matches("[A-Za-z0-9_-]{1,100}")) {
            throw new QuoteException("Ошибка: некорректный scheduleId");
        }
        return value.strip();
    }

    private static String text(Map<String, Object> arguments, String key, String fallback) {
        Object value = arguments == null ? null : arguments.get(key);
        if (value == null) {
            if (fallback != null) {
                return fallback;
            }
            throw new QuoteException("Ошибка: параметр " + key + " обязателен");
        }
        if (value instanceof String string) {
            if (string.isBlank()) {
                throw new QuoteException("Ошибка: параметр " + key + " не должен быть пустым");
            }
            return string.strip();
        }
        if (value instanceof Number number) {
            return number.toString();
        }
        throw new QuoteException("Ошибка: параметр " + key + " должен быть строкой");
    }

    private static String optionalText(Map<String, Object> arguments, String key) {
        Object value = arguments == null ? null : arguments.get(key);
        return value == null ? null : value.toString();
    }

    private static int integer(Object value) {
        if (value == null) {
            return 0;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(value.toString().strip());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static Instant instant(String value) {
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException e) {
            throw new QuoteException("Ошибка: retrievedAt должен быть ISO-8601");
        }
    }

    private static Instant optionalInstant(Map<String, Object> arguments, String key,
                                           Instant fallback) {
        Object value = arguments == null ? null : arguments.get(key);
        if (value == null || (value instanceof String text && text.isBlank())) {
            return fallback;
        }
        try {
            return Instant.parse(value.toString().strip());
        } catch (DateTimeParseException e) {
            throw new QuoteException("Ошибка: параметр " + key + " должен быть ISO-8601");
        }
    }

    private static MonitorCallResult ok(String text) {
        return new MonitorCallResult(text, false);
    }

    private static String json(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new QuoteException("Ошибка: не удалось сформировать результат");
        }
    }

    private static String message(RuntimeException error) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }
}
