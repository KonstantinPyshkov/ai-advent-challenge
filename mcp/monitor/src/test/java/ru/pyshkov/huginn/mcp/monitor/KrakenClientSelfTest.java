package ru.pyshkov.huginn.mcp.monitor;

/** Проверка клиента Kraken без сети: URL, разбор, ошибки и бюджет 5 с. */
public final class KrakenClientSelfTest {

    private static final String BODY = """
            {"error":[],"result":{"XETHZUSD":{
              "a":["1630.6","1","1.000"],"b":["1630.5","1","1.000"],
              "c":["1630.55","0.02000000"],
              "v":["100.0","17400.99"],"t":[10,31244]}}}
            """;

    public static void main(String[] args) {
        String[] requested = new String[1];
        QuoteFetcher fetcher = url -> {
            requested[0] = url;
            return BODY;
        };
        KrakenClient client = new KrakenClient(fetcher, () -> 0L);
        Quote quote = client.fetch("ETH/USD");
        require("ETHUSD".equals(quote.pair()), "пара: " + quote.pair());
        require("1630.55".equals(quote.last()), "цена: " + quote.last());
        require("17400.99".equals(quote.volume24h()), "объём: " + quote.volume24h());
        require(quote.trades24h() == 31244, "сделки: " + quote.trades24h());
        require("kraken".equals(quote.source()), "источник");
        require(requested[0].contains("pair=ETHUSD"), "URL: " + requested[0]);

        require("ETHUSD".equals(KrakenClient.canonicalPair("eth-usd")),
                "нормализация eth-usd");
        require("ETHUSD".equals(KrakenClient.canonicalPair("ETHUSD")),
                "нормализация ETHUSD");
        expectError(() -> KrakenClient.canonicalPair("??"), "некорректная пара");

        KrakenClient broken = new KrakenClient(url -> "{\"error\":[\"EQuery:Unknown asset pair\"]}",
                () -> 0L);
        expectError(() -> broken.fetch("ETHUSD"), "ошибка Kraken");
        KrakenClient empty = new KrakenClient(url -> "{\"error\":[],\"result\":{}}", () -> 0L);
        expectError(() -> empty.fetch("ETHUSD"), "пустой result");

        long[] now = {0L};
        KrakenClient slow = new KrakenClient(url -> {
            now[0] += 6_000_000_000L;
            return BODY;
        }, () -> now[0]);
        expectError(() -> slow.fetch("ETHUSD"), "бюджет 5 с");

        Quote firstKey = new KrakenClient(url -> """
                {"error":[],"result":{"ANYNAME":{"c":["1.5","1"],
                "v":["1.0","2.0"],"t":[1,2]}}}
                """, () -> 0L).fetch("ETHUSD");
        require("1.5".equals(firstKey.last()), "парсинг по первому ключу");
        System.out.println("KrakenClientSelfTest OK");
    }

    private static void expectError(Runnable action, String message) {
        boolean failed = false;
        try {
            action.run();
        } catch (QuoteException e) {
            failed = true;
        }
        require(failed, message);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
