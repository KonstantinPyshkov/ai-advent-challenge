package ru.pyshkov.huginn.agent.hybrid;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.pyshkov.huginn.agent.rag.RagText;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Проверка ответа локальной модели перед решением об облаке.
 *
 * <p>Проверяются пустота, отказ, обрыв по лимиту токенов, зацикливание, длина
 * и обязательный формат: JSON с ключами и размером массива, код с сигнатурой
 * функции, план ровно из {@code N} шагов. Последними проверяются факты. Любой
 * код кроме {@link #OK} означает провал локального ответа.</p>
 */
public final class HybridValidator {

    public static final String OK = "OK";
    public static final String EMPTY = "EMPTY";
    public static final String TOO_SHORT = "TOO_SHORT";
    public static final String REFUSAL = "REFUSAL";
    public static final String LOOP = "LOOP";
    public static final String TRUNCATED = "TRUNCATED";
    public static final String INVALID_JSON = "INVALID_JSON";
    public static final String MISSING_KEYS = "MISSING_KEYS";
    public static final String MISSING_FACTS = "MISSING_FACTS";
    public static final String NO_CODE = "NO_CODE";
    public static final String NO_STEPS = "NO_STEPS";

    /** Фразы отказа: ведём себя консервативно и уходим в облако. */
    private static final List<String> REFUSALS = List.of(
            "не могу", "не знаю", "нет информации", "не удалось",
            "как языковая модель", "не обладаю");

    /** Зацикливание: предложение длиннее 40 знаков повторяется три раза. */
    private static final int LOOP_SENTENCE_CHARS = 40;
    private static final int LOOP_REPEATS = 3;

    private final ObjectMapper json = new ObjectMapper();

    /**
     * Результат проверки.
     *
     * @param code   код проверки
     * @param detail короткая причина для бейджа и отчёта
     */
    public record Validation(String code, String detail) {
        public Validation {
            code = code == null || code.isBlank() ? EMPTY : code;
            detail = detail == null ? "" : detail;
        }

        /** Локальный ответ принят. */
        public boolean ok() {
            return OK.equals(code);
        }
    }

    /**
     * Проверяет ответ.
     *
     * @param answer       текст ответа модели
     * @param expect       ожидания запроса или {@code null}
     * @param finishReason причина завершения модели: {@code length} — обрыв
     * @param minChars     минимум знаков ответа
     * @return код и короткая причина
     */
    public Validation validate(String answer, HybridExpect expect, String finishReason,
                               int minChars) {
        String text = answer == null ? "" : answer;
        if (text.isBlank()) {
            return new Validation(EMPTY, "пустой ответ");
        }
        String normalized = RagText.normalize(text);
        for (String refusal : REFUSALS) {
            if (normalized.contains(refusal)) {
                return new Validation(REFUSAL, "модель отказалась: «" + refusal + "»");
            }
        }
        if (finishReason != null) {
            String reason = finishReason.strip().toLowerCase(Locale.ROOT);
            if ("length".equals(reason) || "max_tokens".equals(reason)) {
                return new Validation(TRUNCATED, "ответ обрезан по лимиту токенов");
            }
        }
        if (loops(normalized)) {
            return new Validation(LOOP, "ответ зациклился");
        }
        if (text.strip().length() < Math.max(0, minChars)) {
            return new Validation(TOO_SHORT, "ответ короче " + Math.max(0, minChars)
                    + " знаков");
        }
        if (expect == null) {
            return new Validation(OK, OK);
        }
        if (HybridExpect.FORMAT_JSON.equals(expect.format())) {
            Validation jsonCheck = validateJson(text, expect);
            if (!jsonCheck.ok()) {
                return jsonCheck;
            }
        } else if (HybridExpect.FORMAT_CODE.equals(expect.format())) {
            Validation codeCheck = validateCode(text, expect);
            if (!codeCheck.ok()) {
                return codeCheck;
            }
        } else if (HybridExpect.FORMAT_STEPS.equals(expect.format())) {
            Validation stepsCheck = validateSteps(text, expect);
            if (!stepsCheck.ok()) {
                return stepsCheck;
            }
        }
        Validation facts = validateFacts(text, expect);
        if (!facts.ok()) {
            return facts;
        }
        return new Validation(OK, OK);
    }

    private static boolean loops(String normalized) {
        Map<String, Integer> counts = new java.util.LinkedHashMap<>();
        for (String sentence : normalized.split("[.!?\\n]+")) {
            String value = sentence.strip();
            if (value.length() <= LOOP_SENTENCE_CHARS) {
                continue;
            }
            int count = counts.merge(value, 1, Integer::sum);
            if (count >= LOOP_REPEATS) {
                return true;
            }
        }
        return false;
    }

    private Validation validateJson(String answer, HybridExpect expect) {
        String payload = stripFence(answer);
        JsonNode root;
        try {
            root = json.readTree(payload);
        } catch (Exception e) {
            return new Validation(INVALID_JSON, "ответ не JSON");
        }
        if (root == null || root.isNull() || root.isMissingNode()) {
            return new Validation(INVALID_JSON, "ответ не JSON");
        }
        if (expect.arraySize() != null) {
            if (!root.isArray()) {
                return new Validation(INVALID_JSON, "ожидался JSON-массив");
            }
            if (root.size() != expect.arraySize()) {
                return new Validation(INVALID_JSON, "массив: ожидалось "
                        + expect.arraySize() + ", получено " + root.size());
            }
            if (!expect.keys().isEmpty()) {
                for (int index = 0; index < root.size(); index++) {
                    JsonNode item = root.get(index);
                    if (item == null || !item.isObject()) {
                        return new Validation(INVALID_JSON, "элемент массива #"
                                + (index + 1) + " не объект");
                    }
                    String missing = missingKey(item, expect.keys());
                    if (missing != null) {
                        return new Validation(MISSING_KEYS, "элемент #" + (index + 1)
                                + ": нет ключа " + missing);
                    }
                }
            }
            return new Validation(OK, OK);
        }
        if (!root.isObject()) {
            return new Validation(INVALID_JSON, "ожидался JSON-объект");
        }
        if (!expect.keys().isEmpty()) {
            String missing = missingKey(root, expect.keys());
            if (missing != null) {
                return new Validation(MISSING_KEYS, "нет ключа " + missing);
            }
        }
        return new Validation(OK, OK);
    }

    private static String missingKey(JsonNode object, List<String> keys) {
        for (String key : keys) {
            if (!object.has(key) || object.get(key).isNull()) {
                return key;
            }
        }
        return null;
    }

    private Validation validateCode(String answer, HybridExpect expect) {
        String signature = expect.signature();
        if (signature == null) {
            return new Validation(OK, OK);
        }
        if (answer.contains(signature) || codeFence(answer).contains(signature)) {
            return new Validation(OK, OK);
        }
        return new Validation(NO_CODE, "нет сигнатуры " + signature);
    }

    private static String codeFence(String answer) {
        StringBuilder code = new StringBuilder();
        boolean inside = false;
        for (String line : answer.split("\n", -1)) {
            if (line.strip().startsWith("```")) {
                inside = !inside;
                continue;
            }
            if (inside) {
                code.append(line).append('\n');
            }
        }
        return code.toString();
    }

    private Validation validateSteps(String answer, HybridExpect expect) {
        int required = expect.steps() == null ? 0 : expect.steps();
        if (required <= 0) {
            return new Validation(OK, OK);
        }
        Set<Integer> seen = new LinkedHashSet<>();
        int numbered = 0;
        for (String line : answer.split("\n", -1)) {
            Matcher matcher = Pattern.compile("^\\s*(\\d+)\\.\\s*\\S").matcher(line);
            if (!matcher.find()) {
                continue;
            }
            numbered++;
            seen.add(Integer.parseInt(matcher.group(1)));
        }
        List<Integer> expected = new ArrayList<>(required);
        for (int number = 1; number <= required; number++) {
            expected.add(number);
        }
        if (numbered != required || !seen.equals(new LinkedHashSet<>(expected))) {
            return new Validation(NO_STEPS, "ожидалось ровно " + required
                    + " шагов, найдено " + numbered);
        }
        return new Validation(OK, OK);
    }

    private static Validation validateFacts(String answer, HybridExpect expect) {
        for (List<String> group : expect.facts()) {
            boolean found = false;
            String first = "";
            for (String alternative : group) {
                for (String value : alternative.split("\\|")) {
                    String candidate = value.strip();
                    if (candidate.isEmpty()) {
                        continue;
                    }
                    if (first.isEmpty()) {
                        first = candidate;
                    }
                    if (RagText.contains(answer, candidate)) {
                        found = true;
                        break;
                    }
                }
                if (found) {
                    break;
                }
            }
            if (!found) {
                return new Validation(MISSING_FACTS, "нет факта: " + first);
            }
        }
        return new Validation(OK, OK);
    }

    /** Снимает обрамляющие {@code ```json ... ```} и обычные обратные кавычки. */
    static String stripFence(String answer) {
        String value = answer == null ? "" : answer.strip();
        if (!value.startsWith("```")) {
            return value;
        }
        int firstNewline = value.indexOf('\n');
        int lastFence = value.lastIndexOf("```");
        if (firstNewline < 0 || lastFence <= firstNewline) {
            return value;
        }
        return value.substring(firstNewline + 1, lastFence).strip();
    }
}
