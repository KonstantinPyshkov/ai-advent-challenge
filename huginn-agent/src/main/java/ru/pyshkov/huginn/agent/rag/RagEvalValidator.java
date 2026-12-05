package ru.pyshkov.huginn.agent.rag;

import ru.pyshkov.huginn.agent.index.DocumentIndexStore;
import ru.pyshkov.huginn.agent.index.IndexedChunk;

import java.util.ArrayList;
import java.util.List;

/**
 * Проверяет контрольные вопросы по локальному индексу до вызовов LLM.
 *
 * <p>Для каждого вопроса чанк находится по {@code chunkId} в стратегии. Затем
 * проверяется, что {@code source} совпадает, текст содержит {@code anchor}
 * и в этом же чанке присутствует хотя бы одна альтернатива каждой группы фактов.
 * Если чанка с таким id нет, source не совпадает или якорь/факт не найден,
 * выбрасывается ошибка; подмены другим чанком нет. Проверка идёт по
 * нормализованному тексту (регистр, ё/е, пробелы, мягкий перенос).
 * При ошибке прогон не начинается.</p>
 */
public final class RagEvalValidator {

    /**
     * Результат проверки одного вопроса.
     *
     * @param question вопрос
     * @param chunk    чанк с якорем и всеми фактами
     */
    public record Validated(RagEvalQuestion question, IndexedChunk chunk) {
    }

    private final DocumentIndexStore store;
    private final String strategy;

    /**
     * Создаёт валидатор.
     *
     * @param store    локальный индекс
     * @param strategy имя стратегии, например {@code structural}
     */
    public RagEvalValidator(DocumentIndexStore store, String strategy) {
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
     * Проверяет все вопросы и возвращает найденные чанки.
     *
     * @param questions контрольные вопросы
     * @return чанк для каждого вопроса в порядке входа
     * @throws RagEvalException если стратегия не сохранена, чанк не найден,
     *                          source не совпадает, якорь не найден
     *                          или в чанке нет обязательного факта
     */
    public List<Validated> validate(List<RagEvalQuestion> questions) {
        if (questions == null) {
            throw new IllegalArgumentException("Список вопросов обязателен");
        }
        if (!store.hasStrategy(strategy)) {
            throw new RagEvalException("Стратегия " + strategy
                    + " не найдена в индексе: сначала выполните индексацию");
        }
        List<IndexedChunk> chunks = store.readChunks(strategy);
        if (chunks == null) {
            chunks = List.of();
        }
        List<Validated> result = new ArrayList<>(questions.size());
        for (int index = 0; index < questions.size(); index++) {
            RagEvalQuestion question = questions.get(index);
            if (question == null) {
                throw new IllegalArgumentException("Вопрос #" + (index + 1) + " не может быть null");
            }
            String label = label(question, index);
            if (question.facts() == null || question.facts().isEmpty()) {
                throw new RagEvalException("вопрос " + label
                        + ": список фактов обязателен и не может быть пустым");
            }
            if (question.chunkId() == null || question.chunkId().isBlank()) {
                throw new RagEvalException("вопрос " + label + ": chunkId обязателен");
            }
            String chunkId = question.chunkId().strip();
            IndexedChunk anchorChunk = findChunkById(chunks, chunkId);
            if (anchorChunk == null) {
                throw new RagEvalException("вопрос " + label + ": чанк " + chunkId
                        + " не найден в стратегии " + strategy);
            }
            if (!sameSource(anchorChunk.source(), question.source())) {
                throw new RagEvalException("вопрос " + label + ": источник " + question.source()
                        + " не совпадает с чанком " + chunkId
                        + " (source " + anchorChunk.source() + ")");
            }
            if (!RagText.contains(anchorChunk.text(), question.anchor())) {
                throw new RagEvalException("вопрос " + label
                        + ": якорь не найден в чанке " + chunkId);
            }
            requireFacts(anchorChunk, question, label);
            result.add(new Validated(question, anchorChunk));
        }
        return List.copyOf(result);
    }

    private static IndexedChunk findChunkById(List<IndexedChunk> chunks, String chunkId) {
        for (IndexedChunk chunk : chunks) {
            if (chunk != null && chunk.chunkId() != null
                    && chunk.chunkId().strip().equals(chunkId)) {
                return chunk;
            }
        }
        return null;
    }

    private static boolean sameSource(String left, String right) {
        if (left == null || right == null) {
            return false;
        }
        return left.strip().equals(right.strip());
    }

    private static void requireFacts(IndexedChunk chunk, RagEvalQuestion question, String label) {
        for (List<String> group : question.facts()) {
            boolean found = false;
            for (String alternative : group) {
                if (RagText.contains(chunk.text(), alternative)) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                throw new RagEvalException("вопрос " + label + ": факт «"
                        + String.join(" / ", group) + "» не найден в чанке с якорем "
                        + chunk.chunkId());
            }
        }
    }

    private static String label(RagEvalQuestion question, int index) {
        String id = question.id();
        return id == null || id.isBlank() ? "#" + (index + 1) : id;
    }
}
