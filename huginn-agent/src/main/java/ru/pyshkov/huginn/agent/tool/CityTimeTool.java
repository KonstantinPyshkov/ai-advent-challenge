package ru.pyshkov.huginn.agent.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.pyshkov.huginn.core.ToolContext;
import ru.pyshkov.huginn.core.ToolPort;
import ru.pyshkov.huginn.core.ToolResult;
import ru.pyshkov.huginn.core.ToolSpec;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class CityTimeTool implements ToolPort {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final DateTimeFormatter FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss (XXX)");
    private static final Set<String> ZONES = ZoneId.getAvailableZoneIds();
    private static final Map<String, String> CITIES = cities();

    private final ToolSpec spec;

    public CityTimeTool() {
        ObjectNode parameters = JSON.createObjectNode();
        parameters.put("type", "object");
        ObjectNode properties = parameters.putObject("properties");
        properties.putObject("city")
                .put("type", "string")
                .put("description", "Город или IANA-зона: Москва, Токио, Europe/Moscow");
        parameters.putArray("required").add("city");
        this.spec = new ToolSpec(
                "city_time",
                "Возвращает текущее время в указанном городе",
                parameters
        );
    }

    @Override
    public ToolSpec spec() {
        return spec;
    }

    @Override
    public ToolResult execute(JsonNode arguments, ToolContext context) {
        String input = arguments.path("city").asText("");
        if (input.isBlank()) {
            return new ToolResult(null, spec.name(), "Ошибка: city пустой", true);
        }
        String key = normalize(input);
        String zoneId = CITIES.get(key);
        if (zoneId == null && ZONES.contains(input.strip())) {
            zoneId = input.strip();
        }
        if (zoneId == null) {
            return new ToolResult(null, spec.name(),
                    "Неизвестный город: " + input
                            + ". Примеры: Москва, Владивосток, Лондон, Токио, Нью-Йорк, Дубай.", true);
        }
        try {
            ZoneId zone = ZoneId.of(zoneId);
            ZonedDateTime time = ZonedDateTime.now(context.clock().withZone(zone));
            return new ToolResult(null, spec.name(),
                    input.strip() + " (" + zoneId + "): " + time.format(FORMAT), false);
        } catch (DateTimeException e) {
            return new ToolResult(null, spec.name(), "Ошибка часового пояса: " + e.getMessage(), true);
        }
    }

    private static Map<String, String> cities() {
        Map<String, String> map = new LinkedHashMap<>();
        add(map, "Europe/Moscow", "москва", "moscow", "мск");
        add(map, "Europe/London", "лондон", "london");
        add(map, "America/New_York", "нью-йорк", "нью йорк", "new york", "nyc");
        add(map, "Asia/Tokyo", "токио", "tokyo");
        add(map, "Asia/Dubai", "дубай", "dubai");
        add(map, "Europe/Berlin", "берлин", "berlin");
        add(map, "Europe/Paris", "париж", "paris");
        add(map, "Asia/Yerevan", "ереван", "yerevan");
        add(map, "Asia/Almaty", "алматы", "almaty");
        add(map, "Europe/Istanbul", "стамбул", "istanbul");
        add(map, "Asia/Vladivostok", "владивосток", "vladivostok");
        add(map, "Asia/Novosibirsk", "новосибирск", "novosibirsk");
        add(map, "Asia/Yekaterinburg", "екатеринбург", "yekaterinburg", "ekaterinburg");
        add(map, "Europe/Moscow", "казань", "kazan", "мурманск", "murmansk");
        add(map, "Europe/Samara", "самара", "samara");
        add(map, "Asia/Omsk", "омск", "omsk");
        add(map, "Asia/Krasnoyarsk", "красноярск", "krasnoyarsk");
        add(map, "Asia/Irkutsk", "иркутск", "irkutsk", "улан-удэ", "ulan-ude");
        add(map, "Asia/Khabarovsk", "хабаровск", "khabarovsk");
        add(map, "Asia/Yakutsk", "якутск", "yakutsk");
        add(map, "Asia/Magadan", "магадан", "magadan");
        add(map, "Asia/Kamchatka", "петропавловск-камчатский", "petropavlovsk-kamchatsky", "камчатка", "kamchatka");
        add(map, "Europe/Kaliningrad", "калининград", "kaliningrad");
        add(map, "Europe/Volgograd", "волгоград", "volgograd");
        add(map, "Europe/Saratov", "саратов", "saratov");
        add(map, "Europe/Astrakhan", "астрахань", "astrakhan");
        add(map, "Europe/Ulyanovsk", "ульяновск", "ulyanovsk");
        add(map, "Europe/Kirov", "киров", "kirov");
        add(map, "Asia/Barnaul", "барнаул", "barnaul");
        add(map, "Asia/Tomsk", "томск", "tomsk");
        add(map, "Asia/Novokuznetsk", "новокузнецк", "novokuznetsk");
        add(map, "Asia/Chita", "чита", "chita");
        add(map, "Europe/Minsk", "минск", "minsk");
        add(map, "Europe/Kyiv", "киев", "kyiv", "kiev");
        add(map, "Asia/Tbilisi", "тбилиси", "tbilisi");
        add(map, "Asia/Baku", "баку", "baku");
        add(map, "Asia/Tashkent", "ташкент", "tashkent");
        add(map, "Asia/Bishkek", "бишкек", "bishkek");
        add(map, "Asia/Dushanbe", "душанбе", "dushanbe");
        add(map, "Asia/Ashgabat", "ашхабад", "ashgabat");
        add(map, "Europe/Chisinau", "кишинев", "chisinau");
        add(map, "Asia/Shanghai", "шанхай", "shanghai", "пекин", "beijing");
        add(map, "Asia/Seoul", "сеул", "seoul");
        add(map, "Asia/Singapore", "сингапур", "singapore");
        add(map, "Europe/Rome", "рим", "rome");
        add(map, "Europe/Madrid", "мадрид", "madrid");
        add(map, "Europe/Amsterdam", "амстердам", "amsterdam");
        add(map, "America/Los_Angeles", "лос-анджелес", "los angeles", "la");
        add(map, "America/Chicago", "чикаго", "chicago");
        add(map, "Australia/Sydney", "сидней", "sydney");
        return Map.copyOf(map);
    }

    private static void add(Map<String, String> map, String zone, String... aliases) {
        for (String alias : aliases) {
            map.put(normalize(alias), zone);
        }
    }

    private static String normalize(String value) {
        return value.toLowerCase(Locale.ROOT)
                .replace('ё', 'е')
                .replaceAll("[^a-zа-я0-9]+", " ")
                .replaceAll("\\s+", " ")
                .strip();
    }
}
