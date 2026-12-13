package ru.pyshkov.huginn.agent.rag.control;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.pyshkov.huginn.agent.rag.RagCitationVerifier;
import ru.pyshkov.huginn.agent.rag.ScoredChunk;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Строгая JSON-схема ответа контрольного прогона.
 *
 * <p>Принимает только один JSON-объект (markdown-ограждения снимаются) с полями
 * {@code answer}, {@code refused}, {@code sources}, {@code citations}. При
 * отказе источников и цитат быть не должно. При ответе источники и цитаты
 * обязательны, {@code chunkId} должен быть среди переданных чанков, source
 * совпадать, а каждая цитата — дословно входить в текст своего чанка.</p>
 */
public final class RagControlSchema {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final RagCitationVerifier VERIFIER = new RagCitationVerifier();
    private static final int MAX_ITEMS = 3;

    /**
     * Проверяет сырой ответ модели.
     *
     * @param raw    сырой текст ответа
     * @param chunks чанки, переданные модели (после возможного усечения)
     * @return результат проверки без исключений
     */
    public Validation validate(String raw, List<ScoredChunk> chunks) {
        List<String> errors = new ArrayList<>();
        if (raw == null || raw.isBlank()) {
            return invalid("пустой ответ модели", errors);
        }
        String json = stripFences(raw);
        if (json.isBlank()) {
            return invalid("пустой ответ модели после снятия markdown", errors);
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(json);
        } catch (JsonProcessingException e) {
            return invalid("невалидный JSON: " + e.getOriginalMessage(), errors);
        }
        if (root == null || root.isNull() || !root.isObject()) {
            return invalid("корень ответа должен быть JSON-объектом", errors);
        }

        String answer = text(root, "answer");
        if (answer.isBlank()) {
            errors.add("пустое поле answer");
        }
        JsonNode refusedNode = root.get("refused");
        boolean refused = false;
        if (refusedNode == null || refusedNode.isNull() || !refusedNode.isBoolean()) {
            errors.add("поле refused должно быть boolean");
        } else {
            refused = refusedNode.asBoolean();
        }

        List<Source> sources = parseSources(root, chunks, errors, refused);
        List<Quote> citations = parseCitations(root, sources, chunks, errors, refused);

        if (refused) {
            if (!refusalAnswer(answer)) {
                errors.add("при refused=true answer должен начинаться с «Не знаю»");
            }
        } else {
            if (answer.isBlank()) {
                // уже добавлено выше
            } else if (refusalAnswer(answer)) {
                errors.add("answer содержит отказ при refused=false");
            }
            if (sources.isEmpty()) {
                errors.add("нет источников");
            } else if (sources.size() > MAX_ITEMS) {
                errors.add("больше 3 источников: " + sources.size());
            }
            if (citations.isEmpty()) {
                errors.add("нет цитат");
            } else if (citations.size() > MAX_ITEMS) {
                errors.add("больше 3 цитат: " + citations.size());
            }
        }

        return new Validation(errors.isEmpty(), List.copyOf(errors), refused, answer,
                List.copyOf(sources), List.copyOf(citations));
    }

    private List<Source> parseSources(JsonNode root, List<ScoredChunk> chunks,
                                      List<String> errors, boolean refused) {
        Map<String, ScoredChunk> byId = chunksById(chunks);
        List<Source> sources = new ArrayList<>();
        Map<Integer, Source> byNumber = new LinkedHashMap<>();
        JsonNode node = root.get("sources");
        if (node == null || node.isNull() || !node.isArray()) {
            errors.add("поле sources должно быть массивом");
            return sources;
        }
        if (refused) {
            if (!node.isEmpty()) {
                errors.add("при refused=true sources должен быть пустым массивом");
            }
            return sources;
        }
        for (int index = 0; index < node.size(); index++) {
            JsonNode item = node.get(index);
            String position = "источник #" + (index + 1);
            if (item == null || !item.isObject()) {
                errors.add(position + ": должен быть объектом");
                continue;
            }
            Integer n = number(item.get("n"));
            if (n == null || n <= 0) {
                errors.add(position + ": n должно быть целым положительным");
                continue;
            }
            String source = text(item, "source");
            String section = text(item, "section");
            // Модель может скопировать маркер «—» из промпта: это пустая секция.
            if ("—".equals(section)) {
                section = "";
            }
            String chunkId = text(item, "chunkId");
            if (source.isBlank()) {
                errors.add(position + ": пустой source");
            }
            if (chunkId.isBlank()) {
                errors.add(position + ": пустой chunkId");
                continue;
            }
            ScoredChunk chunk = byId.get(chunkId);
            if (chunk == null) {
                errors.add("неизвестный chunkId: " + chunkId);
                continue;
            }
            if (!source.isBlank() && !source.equals(chunk.source())) {
                errors.add("source не совпадает с чанком " + chunkId);
            }
            if (!section.isBlank() && !section.equals(chunk.section())) {
                errors.add("section не совпадает с чанком " + chunkId);
            }
            Source parsed = new Source(n, source, section, chunkId);
            if (byNumber.putIfAbsent(n, parsed) != null) {
                errors.add("повторяющийся n источника: " + n);
            }
            sources.add(parsed);
        }
        return sources;
    }

    private List<Quote> parseCitations(JsonNode root, List<Source> sources,
                                       List<ScoredChunk> chunks, List<String> errors,
                                       boolean refused) {
        List<Quote> citations = new ArrayList<>();
        Map<Integer, Source> byNumber = new LinkedHashMap<>();
        for (Source source : sources) {
            byNumber.putIfAbsent(source.n(), source);
        }
        Map<String, ScoredChunk> byId = chunksById(chunks);
        JsonNode node = root.get("citations");
        if (node == null || node.isNull() || !node.isArray()) {
            errors.add("поле citations должно быть массивом");
            return citations;
        }
        if (refused) {
            if (!node.isEmpty()) {
                errors.add("при refused=true citations должен быть пустым массивом");
            }
            return citations;
        }
        for (int index = 0; index < node.size(); index++) {
            JsonNode item = node.get(index);
            String position = "цитата #" + (index + 1);
            if (item == null || !item.isObject()) {
                errors.add(position + ": должна быть объектом");
                continue;
            }
            Integer n = number(item.get("n"));
            if (n == null || n <= 0) {
                errors.add(position + ": n должно быть целым положительным");
                continue;
            }
            String quote = text(item, "quote");
            if (quote.isBlank()) {
                errors.add(position + ": пустая цитата");
                continue;
            }
            Source source = byNumber.get(n);
            if (source == null) {
                errors.add(position + ": нет источника с n=" + n);
                continue;
            }
            ScoredChunk chunk = byId.get(source.chunkId());
            if (chunk == null) {
                errors.add(position + ": чанк " + source.chunkId() + " не передан");
                continue;
            }
            RagCitationVerifier.Verification verification = VERIFIER.verify(
                    quote, chunk.text());
            if (!verification.verified()) {
                errors.add(position + ": цитата не подтверждена в чанке "
                        + source.chunkId() + " (" + verification.reason() + ")");
            }
            citations.add(new Quote(n, quote));
        }
        return citations;
    }

    private static Map<String, ScoredChunk> chunksById(List<ScoredChunk> chunks) {
        Map<String, ScoredChunk> byId = new LinkedHashMap<>();
        if (chunks != null) {
            for (ScoredChunk chunk : chunks) {
                if (chunk != null && chunk.chunkId() != null) {
                    byId.putIfAbsent(chunk.chunkId(), chunk);
                }
            }
        }
        return byId;
    }

    private static Validation invalid(String error, List<String> errors) {
        errors.add(error);
        return new Validation(false, List.copyOf(errors), false, "", List.of(), List.of());
    }

    private static boolean refusalAnswer(String answer) {
        String value = answer == null ? "" : answer.strip().toLowerCase(Locale.ROOT);
        return value.startsWith("не знаю")
                || value.equals(ru.pyshkov.huginn.agent.rag.RagPromptBuilder.CITATIONS_REFUSAL
                .toLowerCase(Locale.ROOT));
    }

    private static Integer number(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isIntegralNumber()) {
            return node.asInt();
        }
        if (node.isTextual()) {
            String value = node.asText().strip();
            if (value.matches("\\d{1,9}")) {
                try {
                    return Integer.parseInt(value);
                } catch (NumberFormatException ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isTextual()) {
            return "";
        }
        return value.asText().strip();
    }

    /**
     * Снимает markdown-ограждения {@code ```json ... ```}.
     */
    static String stripFences(String raw) {
        String text = raw == null ? "" : raw.strip();
        if (!text.startsWith("```")) {
            return text;
        }
        int newline = text.indexOf('\n');
        if (newline >= 0) {
            text = text.substring(newline + 1);
        }
        String trailing = text.stripTrailing();
        if (trailing.endsWith("```")) {
            text = trailing.substring(0, trailing.length() - 3);
        }
        return text.strip();
    }

    /** Источник в ответе модели. */
    public record Source(int n, String source, String section, String chunkId) {
        public Source {
            source = source == null ? "" : source;
            section = section == null ? "" : section;
            chunkId = chunkId == null ? "" : chunkId;
        }
    }

    /** Цитата в ответе модели. */
    public record Quote(int n, String quote) {
        public Quote {
            quote = quote == null ? "" : quote;
        }
    }

    /**
     * Результат проверки.
     *
     * @param valid     схема полностью валидна
     * @param errors    короткие русские причины
     * @param refused   модель отказалась
     * @param answer    текст ответа
     * @param sources   разобранные источники
     * @param citations разобранные цитаты
     */
    public record Validation(boolean valid, List<String> errors, boolean refused,
                             String answer, List<Source> sources, List<Quote> citations) {

        public Validation {
            errors = errors == null ? List.of() : List.copyOf(errors);
            answer = answer == null ? "" : answer;
            sources = sources == null ? List.of() : List.copyOf(sources);
            citations = citations == null ? List.of() : List.copyOf(citations);
        }
    }
}
