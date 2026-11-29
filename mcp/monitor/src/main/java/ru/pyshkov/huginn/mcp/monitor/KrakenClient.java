package ru.pyshkov.huginn.mcp.monitor;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.function.LongSupplier;

/**
 * Kraken: публичный тикер пары без ключа. Один HTTP-запрос в бюджете 5 с;
 * ошибки — доменным исключением, которое инструмент отдаёт как isError.
 */
public final class KrakenClient implements QuoteSource {

    static final Duration TOTAL_BUDGET = Duration.ofSeconds(5);

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TICKER_URL =
            "https://api.kraken.com/0/public/Ticker?pair=%s";

    private final QuoteFetcher fetcher;
    private final LongSupplier nanoClock;

    public KrakenClient() {
        this(new HttpQuoteFetcher());
    }

    public KrakenClient(QuoteFetcher fetcher) {
        this(fetcher, System::nanoTime);
    }

    KrakenClient(QuoteFetcher fetcher, LongSupplier nanoClock) {
        this.fetcher = fetcher;
        this.nanoClock = nanoClock;
    }

    @Override
    public Quote fetch(String pair) {
        String canonical = canonicalPair(pair);
        long started = nanoClock.getAsLong();
        String body = fetch(TICKER_URL.formatted(canonical), started);
        return parse(body, canonical);
    }

    /** Принимает ETH/USD, ETH-USD и ETHUSD; наружу отдаёт ETHUSD. */
    public static String canonicalPair(String pair) {
        if (pair == null || pair.isBlank()) {
            throw new QuoteException("Ошибка: параметр pair не должен быть пустым");
        }
        String canonical = pair.toUpperCase()
                .replace("-", "")
                .replace("/", "")
                .replace("_", "")
                .strip();
        if (!canonical.matches("[A-Z0-9]{5,20}")) {
            throw new QuoteException("Ошибка: некорректная пара: " + pair);
        }
        return canonical;
    }

    private String fetch(String url, long started) {
        if (elapsedMillis(started) > TOTAL_BUDGET.toMillis()) {
            throw new QuoteException("Ошибка: Kraken не ответил за 5 с");
        }
        try {
            String body = fetcher.get(url);
            if (body == null || body.isBlank()) {
                throw new QuoteException("Ошибка: Kraken вернул пустой ответ");
            }
            if (elapsedMillis(started) > TOTAL_BUDGET.toMillis()) {
                throw new QuoteException("Ошибка: Kraken не ответил за 5 с");
            }
            return body;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new QuoteException("Ошибка: запрос к Kraken прерван");
        } catch (IOException e) {
            throw new QuoteException("Ошибка: Kraken недоступен: " + reason(e));
        }
    }

    private Quote parse(String body, String pair) {
        JsonNode root;
        try {
            root = JSON.readTree(body);
        } catch (JsonProcessingException e) {
            throw new QuoteException("Ошибка: Kraken вернул некорректный ответ");
        }
        JsonNode errors = root.path("error");
        if (errors.isArray() && !errors.isEmpty()) {
            throw new QuoteException("Ошибка Kraken: " + errors.get(0).asText());
        }
        JsonNode result = root.path("result");
        if (!result.isObject() || result.isEmpty()) {
            throw new QuoteException("Ошибка: Kraken не вернул тикер пары " + pair);
        }
        Iterator<JsonNode> values = result.elements();
        JsonNode ticker = values.next();
        String last = text(ticker.path("c"), 0, "последняя цена");
        String volume = text(ticker.path("v"), 1, "объём");
        int trades = number(ticker.path("t"), 1, "число сделок");
        BigDecimal value = decimal(last);
        if (value.signum() <= 0) {
            throw new QuoteException("Ошибка: Kraken вернул некорректную цену");
        }
        return new Quote(pair, last, volume, trades, Instant.now(), "kraken");
    }

    private static String text(JsonNode array, int index, String field) {
        if (!array.isArray() || array.size() <= index || array.get(index).isNull()) {
            throw new QuoteException("Ошибка: в тикере нет поля «" + field + "»");
        }
        return array.get(index).asText();
    }

    private static int number(JsonNode array, int index, String field) {
        if (!array.isArray() || array.size() <= index || array.get(index).isNull()) {
            throw new QuoteException("Ошибка: в тикере нет поля «" + field + "»");
        }
        return array.get(index).asInt();
    }

    static BigDecimal decimal(String text) {
        try {
            return new BigDecimal(text.strip());
        } catch (NumberFormatException e) {
            throw new QuoteException("Ошибка: цена не является числом");
        }
    }

    private long elapsedMillis(long started) {
        return (nanoClock.getAsLong() - started) / 1_000_000L;
    }

    private static String reason(IOException error) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }
}
