package ru.pyshkov.huginn.agent.hybrid;

import java.util.List;

/** Самотест проверки ответа Дня 30. */
public final class HybridValidatorSelfTest {

    private static final HybridValidator VALIDATOR = new HybridValidator();

    public static void main(String[] args) {
        okCases();
        failureCodes();
        jsonCases();
        codeAndSteps();
        System.out.println("HybridValidatorSelfTest OK");
    }

    private static void okCases() {
        HybridExpect expect = new HybridExpect(HybridExpect.LOCAL_OR_CLOUD,
                List.of(List.of("391")), null, List.of(), null, null, null, 1);
        expect(expect, "Ответ: 391.", null, 1, HybridValidator.OK);

        HybridExpect noExpect = HybridExpect.any();
        expect(noExpect, "Любой достаточно длинный ответ без ограничений.", null, 1,
                HybridValidator.OK);
    }

    private static void failureCodes() {
        HybridExpect any = HybridExpect.any();
        expect(any, "", null, 1, HybridValidator.EMPTY);
        expect(any, "   ", null, 1, HybridValidator.EMPTY);
        expect(any, "ok", null, 10, HybridValidator.TOO_SHORT);
        expect(any, "Не знаю, как это сделать.", null, 1, HybridValidator.REFUSAL);
        expect(any, "Я не могу помочь с этим.", null, 1, HybridValidator.REFUSAL);
        expect(any, "Ответ обрезан.", "length", 1, HybridValidator.TRUNCATED);
        expect(any, "Ответ обрезан.", "max_tokens", 1, HybridValidator.TRUNCATED);

        String loopSentence = "Это очень длинное предложение для проверки зацикливания ответа";
        String loop = loopSentence + ". " + loopSentence + ". " + loopSentence + ".";
        expect(any, loop, null, 1, HybridValidator.LOOP);

        HybridExpect facts = new HybridExpect(HybridExpect.LOCAL_OR_CLOUD,
                List.of(List.of("марж|18")), null, List.of(), null, null, null, 1);
        expect(facts, "Прибыль выросла, но точных цифр нет.", null, 1,
                HybridValidator.MISSING_FACTS);
        expect(facts, "Маржа 18 процентов.", null, 1, HybridValidator.OK);
        expect(facts, "Выручка 18.", null, 1, HybridValidator.OK);
    }

    private static void jsonCases() {
        HybridExpect object = new HybridExpect(HybridExpect.LOCAL_OR_CLOUD, List.of(),
                HybridExpect.FORMAT_JSON, List.of("фио", "телефон"), null, null, null,
                1);
        expect(object, "не json", null, 1, HybridValidator.INVALID_JSON);
        expect(object, "{\"фио\":\"Петров\"}", null, 1, HybridValidator.MISSING_KEYS);
        expect(object, "{\"фио\":\"Петров\",\"телефон\":\"+7\"}", null, 1,
                HybridValidator.OK);
        expect(object, "```json\n{\"фио\":\"Петров\",\"телефон\":\"+7\"}\n```", null, 1,
                HybridValidator.OK);
        expect(object, "[]", null, 1, HybridValidator.INVALID_JSON);

        HybridExpect array = new HybridExpect(HybridExpect.LOCAL_OR_CLOUD, List.of(),
                HybridExpect.FORMAT_JSON, List.of("город", "регион"), 3, null, null, 1);
        expect(array, "{\"город\":\"Москва\",\"регион\":\"Москва\"}", null, 1,
                HybridValidator.INVALID_JSON);
        expect(array, "[{\"город\":\"Москва\",\"регион\":\"Москва\"}]", null, 1,
                HybridValidator.INVALID_JSON);
        expect(array, "[{\"город\":\"Москва\",\"регион\":\"Москва\"},"
                        + "{\"город\":\"Тула\",\"регион\":\"Тульская\"},"
                        + "{\"город\":\"Сочи\",\"регион\":\"Краснодарский\"}]", null, 1,
                HybridValidator.OK);
        expect(array, "[{\"город\":\"Москва\",\"регион\":\"Москва\"},"
                        + "{\"город\":\"Тула\"},"
                        + "{\"город\":\"Сочи\",\"регион\":\"Краснодарский\"}]", null, 1,
                HybridValidator.MISSING_KEYS);

        String json12 = array12();
        HybridExpect strict = new HybridExpect(HybridExpect.CLOUD, List.of(),
                HybridExpect.FORMAT_JSON, List.of("город", "регион"), 12, null, null, 1);
        expect(strict, json12, null, 1, HybridValidator.OK);
    }

    private static String array12() {
        StringBuilder json = new StringBuilder("[");
        for (int index = 1; index <= 12; index++) {
            if (index > 1) {
                json.append(',');
            }
            json.append("{\"город\":\"Город ").append(index)
                    .append("\",\"регион\":\"Регион ").append(index).append("\"}");
        }
        return json.append(']').toString();
    }

    private static void codeAndSteps() {
        HybridExpect code = new HybridExpect(HybridExpect.LOCAL_OR_CLOUD, List.of(),
                HybridExpect.FORMAT_CODE, List.of(), null, "def average(", null, 1);
        expect(code, "Это просто текст без функции.", null, 1, HybridValidator.NO_CODE);
        expect(code, "```python\ndef average(nums):\n    return sum(nums) / len(nums)\n```",
                null, 1, HybridValidator.OK);
        expect(code, "def average(nums):\n    return sum(nums) / len(nums)", null, 1,
                HybridValidator.OK);

        HybridExpect steps = new HybridExpect(HybridExpect.LOCAL_OR_CLOUD, List.of(),
                HybridExpect.FORMAT_STEPS, List.of(), null, null, 3, 1);
        expect(steps, "1. Первый шаг.\n2. Второй шаг.", null, 1,
                HybridValidator.NO_STEPS);
        expect(steps, "1. Первый шаг.\n2. Второй шаг.\n3. Третий шаг.", null, 1,
                HybridValidator.OK);
        expect(steps, "1. Первый шаг.\n2. Второй шаг.\n4. Четвёртый шаг.", null, 1,
                HybridValidator.NO_STEPS);
    }

    private static void expect(HybridExpect expect, String answer, String finishReason,
                               int minChars, String code) {
        HybridValidator.Validation validation = VALIDATOR.validate(answer, expect,
                finishReason, minChars);
        require(code.equals(validation.code()), "ожидался " + code + ", получен "
                + validation.code() + " (" + validation.detail() + ") для ответа: "
                + answer);
        if (!HybridValidator.OK.equals(code)) {
            require(!validation.detail().isBlank(), "у кода " + code + " нет причины");
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
