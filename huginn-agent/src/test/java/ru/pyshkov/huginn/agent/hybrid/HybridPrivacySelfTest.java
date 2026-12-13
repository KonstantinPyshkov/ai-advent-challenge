package ru.pyshkov.huginn.agent.hybrid;

import java.nio.file.Path;
import java.util.List;

/** Самотест приватности Дня 30. */
public final class HybridPrivacySelfTest {

    public static void main(String[] args) {
        Path queries = Path.of("config/day30/queries.json");
        HybridQuestionLoader loader = new HybridQuestionLoader();
        List<HybridQuery> all = loader.load(queries);
        int privateChecked = 0;
        for (HybridQuery query : all) {
            if ("private".equals(query.category())) {
                privateChecked++;
                require(HybridPrivacy.isPrivate(query.text()),
                        "приватный запрос не распознан: " + query.id());
            } else if (query.isLong()) {
                require(!HybridPrivacy.isPrivate(query.text()),
                        "длинный документ ошибочно признан приватным: " + query.id());
            } else {
                require(!HybridPrivacy.isPrivate(query.text()),
                        "обычный запрос ошибочно признан приватным: " + query.id());
            }
        }
        require(privateChecked == 4, "приватных запросов: " + privateChecked);

        require(HybridPrivacy.isPrivate("Не отправляй в облако этот текст"),
                "явный запрет не распознан");
        require(HybridPrivacy.isPrivate("не отправлять в облако"),
                "явный запрет 2 не распознан");
        require(HybridPrivacy.isPrivate("работаем без облака"),
                "«без облака» не распознано");
        require(HybridPrivacy.isPrivate("только локально, пожалуйста"),
                "«только локально» не распознано");

        require(HybridPrivacy.isPrivate("Мой паспорт 45 00 123456"),
                "паспорт не распознан");
        require(HybridPrivacy.isPrivate("телефон +7 (916) 000-00-00"),
                "телефон не распознан");
        require(HybridPrivacy.isPrivate("карта 4111 1111 1111 1111"),
                "номер карты не распознан");
        require(HybridPrivacy.isPrivate("ИНН 770000000000"),
                "ИНН не распознан");
        require(HybridPrivacy.isPrivate("СНИЛС 123-456-789 01"),
                "СНИЛС не распознан");
        require(HybridPrivacy.isPrivate("себестоимость выросла"),
                "себестоимость не распознана");
        require(HybridPrivacy.isPrivate("это конфиденциально"),
                "конфиденциально не распознано");

        String[] neutral = {
                "Сколько будет 17 × 23? Ответь одним числом.",
                "Назови столицу Австралии. Ответь одним словом.",
                "Что такое HTTP? Ответь двумя предложениями.",
                "Напиши функцию на Python average(nums), которая считает среднее.",
                "Сравни два тарифа: 900 рублей и 1200 рублей за месяц.",
                "Что такое инновация?",
                "Как работает фотосинтез?",
                "Опиши картину Левитана"
        };
        for (String text : neutral) {
            require(!HybridPrivacy.isPrivate(text), "ложная приватность: " + text);
        }

        // Короткие маркеры ищутся по границе слова, но остаются приватными.
        require(HybridPrivacy.isPrivate("Мой ИНН 770000000000"),
                "ИНН отдельным словом не распознан");
        require(HybridPrivacy.isPrivate("ИНН в справке указан"),
                "ИНН в начале строки не распознан");
        require(HybridPrivacy.isPrivate("ФОТ 1 300 000 ₽"),
                "ФОТ не распознан");
        require(HybridPrivacy.isPrivate("анализ ДНК готов"),
                "ДНК не распознано");
        // Основы словоформ по-прежнему ловятся подстрокой.
        require(HybridPrivacy.isPrivate("выручка выросла"),
                "выручка (основа «выручк») не распознана");
        require(HybridPrivacy.isPrivate("выписка по счёту"),
                "выписка (основа «выписк») не распознана");
        require(HybridPrivacy.isPrivate("мой адрес — ул. Лесная, 14"),
                "адрес не распознан");
        require(!HybridPrivacy.isPrivate(null), "null не должен быть приватным");
        require(!HybridPrivacy.isPrivate(""), "пустой текст не должен быть приватным");
        System.out.println("HybridPrivacySelfTest OK");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
