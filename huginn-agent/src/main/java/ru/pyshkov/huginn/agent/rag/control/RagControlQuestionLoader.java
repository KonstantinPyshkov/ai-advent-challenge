package ru.pyshkov.huginn.agent.rag.control;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.pyshkov.huginn.agent.index.DocumentIndexStore;
import ru.pyshkov.huginn.agent.index.IndexedChunk;
import ru.pyshkov.huginn.agent.rag.RagText;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Загружает и разрешает вопросы/ловушки контрольного прогона по локальному
 * индексу.
 *
 * <p>Требуется ровно 10 вопросов и 5 ловушек, уникальные id и непустые
 * source/anchor/facts. Якорный чанк ищется по {@code chunkId} (если он есть в
 * индексе с тем же source), иначе по {@code source + anchor}. Каждая группа
 * facts должна встретиться хотя бы в одном чанке того же source — не обязательно
 * в якорном. Полные тексты чанков наружу не отдаются.</p>
 */
public final class RagControlQuestionLoader {

    public static final int REQUIRED_QUESTIONS = 10;
    public static final int REQUIRED_TRAPS = 5;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final DocumentIndexStore store;
    private final String strategy;

    public RagControlQuestionLoader(DocumentIndexStore store, String strategy) {
        if (store == null) {
            throw new IllegalArgumentException("Хранилище индекса обязательно");
        }
        if (strategy == null || strategy.isBlank()) {
            throw new IllegalArgumentException("Стратегия индекса обязательна");
        }
        this.store = store;
        this.strategy = strategy;
    }

    /**
     * Читает оба файла и разрешает вопросы по индексу.
     *
     * @param questionsPath путь к 10 вопросам
     * @param trapsPath     путь к 5 ловушкам
     * @return проверенный набор
     * @throws RagControlException если файл не читается, формат неверен или
     *                             чанк/факты не найдены в индексе
     */
    public RagControlQuestions load(Path questionsPath, Path trapsPath) {
        List<IndexedChunk> chunks = chunks();
        List<RagControlQuestion> questions = parseQuestions(questionsPath, chunks);
        List<RagControlTrap> traps = parseTraps(trapsPath);
        return new RagControlQuestions(questions, traps);
    }

    private List<IndexedChunk> chunks() {
        try {
            List<IndexedChunk> chunks = store.readChunks(strategy);
            return chunks == null ? List.of() : chunks;
        } catch (RuntimeException e) {
            throw new RagControlException("Не удалось прочитать чанки стратегии "
                    + strategy + ": " + message(e), e);
        }
    }

    private List<RagControlQuestion> parseQuestions(Path path, List<IndexedChunk> chunks) {
        JsonNode root = readObject(path, "вопросов");
        JsonNode array = root.get("questions");
        if (array == null || !array.isArray()) {
            throw new RagControlException("В файле вопросов контрольного прогона "
                    + "отсутствует массив questions: " + path);
        }
        if (array.size() != REQUIRED_QUESTIONS) {
            throw new RagControlException("Контрольный прогон требует ровно "
                    + REQUIRED_QUESTIONS + " вопросов, найдено " + array.size());
        }
        Set<String> ids = new LinkedHashSet<>();
        List<RagControlQuestion> questions = new ArrayList<>(array.size());
        for (int index = 0; index < array.size(); index++) {
            questions.add(parseQuestion(array.get(index), index, ids, chunks));
        }
        return List.copyOf(questions);
    }

    private RagControlQuestion parseQuestion(JsonNode node, int index, Set<String> ids,
                                             List<IndexedChunk> chunks) {
        String position = "вопрос #" + (index + 1);
        if (node == null || !node.isObject()) {
            throw new RagControlException(position + ": должен быть JSON-объектом");
        }
        String id = requiredText(node, "id", position);
        String label = position + " (id " + id + ")";
        if (!ids.add(id)) {
            throw new RagControlException(label + ": повторяющийся id");
        }
        String question = requiredText(node, "question", label);
        String source = requiredText(node, "source", label).strip();
        String anchor = requiredText(node, "anchor", label);
        String expected = requiredText(node, "expected", label);
        String chunkId = optionalText(node, "chunkId");
        List<List<String>> facts = facts(node, label);
        if (facts.isEmpty()) {
            throw new RagControlException(label + ": список facts обязателен "
                    + "и не может быть пустым");
        }

        List<IndexedChunk> sourceChunks = sourceChunks(chunks, source);
        if (sourceChunks.isEmpty()) {
            throw new RagControlException(label + ": в индексе нет чанков источника "
                    + source + " для якоря \"" + anchor + "\"");
        }
        IndexedChunk resolved = resolveChunk(sourceChunks, source, chunkId, anchor, label);
        for (int groupIndex = 0; groupIndex < facts.size(); groupIndex++) {
            if (!factsGroupPresent(sourceChunks, facts.get(groupIndex))) {
                throw new RagControlException(label + ": группа фактов #"
                        + (groupIndex + 1) + " не найдена ни в одном чанке источника "
                        + source + ": " + facts.get(groupIndex));
            }
        }
        return new RagControlQuestion(id, question, source, anchor, expected, facts,
                chunkId, resolved.chunkId(), category(source));
    }

    private List<RagControlTrap> parseTraps(Path path) {
        JsonNode root = readObject(path, "ловушек");
        JsonNode array = root.get("questions");
        if (array == null || !array.isArray()) {
            array = root.get("traps");
        }
        if (array == null || !array.isArray()) {
            throw new RagControlException("В файле ловушек контрольного прогона "
                    + "отсутствует массив questions: " + path);
        }
        if (array.size() != REQUIRED_TRAPS) {
            throw new RagControlException("Контрольный прогон требует ровно "
                    + REQUIRED_TRAPS + " ловушек, найдено " + array.size());
        }
        Set<String> ids = new LinkedHashSet<>();
        List<RagControlTrap> traps = new ArrayList<>(array.size());
        for (int index = 0; index < array.size(); index++) {
            JsonNode node = array.get(index);
            String position = "ловушка #" + (index + 1);
            if (node == null || !node.isObject()) {
                throw new RagControlException(position + ": должна быть JSON-объектом");
            }
            String id = requiredText(node, "id", position);
            String label = position + " (id " + id + ")";
            if (!ids.add(id)) {
                throw new RagControlException(label + ": повторяющийся id");
            }
            traps.add(new RagControlTrap(id,
                    requiredText(node, "question", label),
                    optionalText(node, "topic"),
                    optionalText(node, "whyAbsent")));
        }
        return List.copyOf(traps);
    }

    private static IndexedChunk resolveChunk(List<IndexedChunk> sourceChunks, String source,
                                             String chunkId, String anchor, String label) {
        if (chunkId != null && !chunkId.isBlank()) {
            for (IndexedChunk chunk : sourceChunks) {
                // Старый chunkId мог остаться от другого индекса: принимаем его,
                // только если в тексте действительно есть ожидаемый якорь.
                if (chunkId.equals(chunk.chunkId())
                        && RagText.contains(chunk.text(), anchor)) {
                    return chunk;
                }
            }
        }
        for (IndexedChunk chunk : sourceChunks) {
            if (RagText.contains(chunk.text(), anchor)) {
                return chunk;
            }
        }
        throw new RagControlException(label + ": якорь не найден в источнике "
                + source + ": \"" + anchor + "\"");
    }

    private static List<IndexedChunk> sourceChunks(List<IndexedChunk> chunks, String source) {
        List<IndexedChunk> found = new ArrayList<>();
        for (IndexedChunk chunk : chunks) {
            if (chunk != null && chunk.source() != null
                    && source.equals(chunk.source().strip())) {
                found.add(chunk);
            }
        }
        return found;
    }

    private static boolean factsGroupPresent(List<IndexedChunk> chunks, List<String> group) {
        for (IndexedChunk chunk : chunks) {
            for (String alternative : group) {
                if (RagText.contains(chunk.text(), alternative)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static List<List<String>> facts(JsonNode node, String label) {
        JsonNode factsNode = node.get("facts");
        if (factsNode == null || !factsNode.isArray() || factsNode.isEmpty()) {
            throw new RagControlException(label + ": список facts обязателен "
                    + "и не может быть пустым");
        }
        List<List<String>> facts = new ArrayList<>(factsNode.size());
        for (int groupIndex = 0; groupIndex < factsNode.size(); groupIndex++) {
            JsonNode groupNode = factsNode.get(groupIndex);
            if (groupNode == null || !groupNode.isArray() || groupNode.isEmpty()) {
                throw new RagControlException(label + ": группа фактов #"
                        + (groupIndex + 1) + " должна быть непустым массивом");
            }
            List<String> group = new ArrayList<>(groupNode.size());
            for (int alternativeIndex = 0;
                 alternativeIndex < groupNode.size(); alternativeIndex++) {
                JsonNode alternative = groupNode.get(alternativeIndex);
                if (alternative == null || !alternative.isTextual()
                        || alternative.asText().isBlank()) {
                    throw new RagControlException(label + ": альтернатива #"
                            + (alternativeIndex + 1) + " в группе фактов #"
                            + (groupIndex + 1) + " должна быть непустой строкой");
                }
                group.add(alternative.asText().strip());
            }
            facts.add(List.copyOf(group));
        }
        return List.copyOf(facts);
    }

    /**
     * Категория вопроса по source: книга, конфиг, код или прочее.
     */
    public static String category(String source) {
        String value = source == null ? "" : source.toLowerCase(Locale.ROOT);
        if (value.contains("history")) {
            return "book";
        }
        if (value.contains("config-readme")) {
            return "config";
        }
        if (value.contains(".java")) {
            return "code";
        }
        return "other";
    }

    private static JsonNode readObject(Path path, String what) {
        if (path == null) {
            throw new RagControlException("Путь к файлу " + what
                    + " контрольного прогона не задан");
        }
        if (!Files.exists(path)) {
            throw new RagControlException("Файл " + what + " контрольного прогона "
                    + "не найден: " + path);
        }
        if (!Files.isRegularFile(path)) {
            throw new RagControlException("Путь к файлу " + what
                    + " контрольного прогона не является файлом: " + path);
        }
        String json;
        try {
            json = Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new RagControlException("Не удалось прочитать файл " + what
                    + " контрольного прогона " + path + ": " + e.getMessage(), e);
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(json);
        } catch (JsonProcessingException e) {
            throw new RagControlException("Некорректный JSON в файле " + what
                    + " контрольного прогона " + path + ": " + e.getOriginalMessage(), e);
        }
        if (root == null || root.isNull() || !root.isObject()) {
            throw new RagControlException("Корень файла " + what
                    + " контрольного прогона должен быть JSON-объектом: " + path);
        }
        return root;
    }

    private static String requiredText(JsonNode node, String field, String label) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isTextual()
                || value.asText().isBlank()) {
            throw new RagControlException(label + ": поле " + field
                    + " обязательно и не может быть пустым");
        }
        return value.asText().strip();
    }

    private static String optionalText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isTextual()
                || value.asText().isBlank()) {
            return null;
        }
        return value.asText().strip();
    }

    private static String message(RuntimeException e) {
        String text = e.getMessage();
        return text == null || text.isBlank() ? e.getClass().getSimpleName() : text;
    }
}
