package ru.pyshkov.huginn.mcp.travel;

import java.util.Locale;

/**
 * Учебный каталог маршрутов. Данные детерминированы и не зависят от сети;
 * вариант {@code alt} даёт альтернативный маршрут для второго экземпляра.
 */
public final class RouteCatalog {

    public static final String MAIN = "main";
    public static final String ALT = "alt";

    private final String variant;

    public RouteCatalog(String variant) {
        String value = variant == null ? "" : variant.strip().toLowerCase(Locale.ROOT);
        this.variant = ALT.equals(value) ? ALT : MAIN;
    }

    public Route find(String from, String to) {
        String key = key(from) + "|" + key(to);
        if ("саранск|сочи".equals(key)) {
            return ALT.equals(variant)
                    ? new Route("Саранск", "Сочи", 1_560, 22,
                            "М4 «Дон», объезд Волгограда", ALT)
                    : new Route("Саранск", "Сочи", 1_540, 21,
                            "М4 «Дон»", MAIN);
        }
        throw new TravelException("Ошибка: маршрут «" + safe(from) + " — " + safe(to)
                + "» не найден");
    }

    static String key(String city) {
        return safe(city).toLowerCase(Locale.ROOT).replace('ё', 'е');
    }

    private static String safe(String value) {
        return value == null ? "" : value.strip();
    }
}
