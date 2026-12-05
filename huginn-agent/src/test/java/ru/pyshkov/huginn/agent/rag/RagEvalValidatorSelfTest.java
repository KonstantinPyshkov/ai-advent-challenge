package ru.pyshkov.huginn.agent.rag;

import ru.pyshkov.huginn.agent.index.DocumentIndexStore;
import ru.pyshkov.huginn.agent.index.IndexedChunk;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Самотест валидатора вопросов по локальному индексу. */
public final class RagEvalValidatorSelfTest {

    private static final String SOURCE = "data/documents/book.md";

    public static void main(String[] args) {
        findsChunkByIdAndFacts();
        normalizesCaseYoSpacesAndSoftHyphen();
        anchorMissingIsReported();
        factMissingIsReported();
        sourceMismatchIsReported();
        chunkNotFoundIsReported();
        emptyChunkIdIsReported();
        missingStrategyIsReported();
        emptyFactsAreReported();
        System.out.println("RagEvalValidatorSelfTest OK");
    }

    private static void findsChunkByIdAndFacts() {
        FakeStore store = store(
                chunk("c2", SOURCE, "В 1147 году Юрий Долгорукий основал Москву."),
                chunk("c1", SOURCE, "В 1147 году Юрий Долгорукий основал Москву."));
        RagEvalQuestion question = question("q1", SOURCE, "c1", "1147 год",
                List.of(List.of("москв"), List.of("юрий", "долгорукий")));

        List<RagEvalValidator.Validated> validated =
                new RagEvalValidator(store, "structural").validate(List.of(question));
        require(validated.size() == 1, "проверено вопросов: " + validated.size());
        require("c1".equals(validated.get(0).chunk().chunkId()),
                "выбран не тот чанк: " + validated.get(0).chunk().chunkId());
        require(validated.get(0).chunk().text().contains("Москву"), "потерян текст чанка");
        require(validated.get(0).question() == question, "потерян вопрос");
    }

    private static void normalizesCaseYoSpacesAndSoftHyphen() {
        FakeStore store = store(chunk("c1", SOURCE,
                "Мос\u00ADква — столица.   Ёлка растёт."));
        RagEvalQuestion question = question("q1", SOURCE, "c1", "ЁЛКА",
                List.of(List.of("москва"), List.of("столица")));

        List<RagEvalValidator.Validated> validated =
                new RagEvalValidator(store, "structural").validate(List.of(question));
        require(validated.size() == 1, "вопрос не прошёл нормализацию");
    }

    private static void anchorMissingIsReported() {
        FakeStore store = store(
                chunk("c1", SOURCE, "Текст без нужного якоря."),
                chunk("c2", SOURCE, "Пётр I основал Санкт-Петербург в 1703 году."));
        RagEvalQuestion question = question("q1", SOURCE, "c1", "Пётр",
                List.of(List.of("петербург")));

        RagEvalException error = expectRagEval(() ->
                new RagEvalValidator(store, "structural").validate(List.of(question)));
        require(error.getMessage().contains("вопрос q1"),
                "сообщение без id: " + error.getMessage());
        require(error.getMessage().contains("якорь не найден"),
                "сообщение: " + error.getMessage());
        require(error.getMessage().contains("c1"),
                "сообщение без chunkId: " + error.getMessage());
    }

    private static void factMissingIsReported() {
        FakeStore store = store(chunk("c1", SOURCE,
                "В 1147 году Юрий Долгорукий основал Москву."));
        RagEvalQuestion question = question("q1", SOURCE, "c1", "1147",
                List.of(List.of("петербург")));

        RagEvalException error = expectRagEval(() ->
                new RagEvalValidator(store, "structural").validate(List.of(question)));
        require(error.getMessage().contains("факт"),
                "сообщение: " + error.getMessage());
        require(error.getMessage().contains("не найден в чанке с якорем"),
                "сообщение: " + error.getMessage());
        require(error.getMessage().contains("петербург"),
                "сообщение без факта: " + error.getMessage());
    }

    private static void sourceMismatchIsReported() {
        FakeStore store = store(
                chunk("c1", "data/documents/other.md", "В 1147 году основана Москва."),
                chunk("c2", SOURCE, "В 1147 году основана Москва."));
        RagEvalQuestion question = question("q1", SOURCE, "c1", "1147",
                List.of(List.of("москва")));

        RagEvalException error = expectRagEval(() ->
                new RagEvalValidator(store, "structural").validate(List.of(question)));
        require(error.getMessage().contains("источник"),
                "сообщение: " + error.getMessage());
        require(error.getMessage().contains("не совпадает"),
                "сообщение: " + error.getMessage());
        require(error.getMessage().contains("c1"),
                "сообщение без chunkId: " + error.getMessage());
    }

    private static void chunkNotFoundIsReported() {
        FakeStore store = store(chunk("c1", SOURCE, "В 1147 году основана Москва."));
        RagEvalQuestion question = question("q1", SOURCE, "c2", "1147",
                List.of(List.of("москва")));

        RagEvalException error = expectRagEval(() ->
                new RagEvalValidator(store, "structural").validate(List.of(question)));
        require(error.getMessage().contains("чанк c2 не найден"),
                "сообщение: " + error.getMessage());
        require(error.getMessage().contains("structural"),
                "сообщение без стратегии: " + error.getMessage());
    }

    private static void emptyChunkIdIsReported() {
        FakeStore store = store(chunk("c1", SOURCE, "В 1147 году основана Москва."));
        RagEvalQuestion question = question("q1", SOURCE, " ", "1147",
                List.of(List.of("москва")));

        RagEvalException error = expectRagEval(() ->
                new RagEvalValidator(store, "structural").validate(List.of(question)));
        require(error.getMessage().contains("chunkId обязателен"),
                "сообщение: " + error.getMessage());
    }

    private static void missingStrategyIsReported() {
        FakeStore store = new FakeStore();
        store.chunks.put("fixed", List.of(chunk("c1", SOURCE, "Текст.")));
        RagEvalQuestion question = question("q1", SOURCE, "c1", "Текст",
                List.of(List.of("текст")));

        RagEvalException error = expectRagEval(() ->
                new RagEvalValidator(store, "structural").validate(List.of(question)));
        require(error.getMessage().contains("structural"),
                "сообщение: " + error.getMessage());
        require(error.getMessage().contains("не найдена"),
                "сообщение: " + error.getMessage());
    }

    private static void emptyFactsAreReported() {
        FakeStore store = store(chunk("c1", SOURCE, "Текст."));
        RagEvalQuestion question = question("q1", SOURCE, "c1", "Текст", List.of());

        RagEvalException error = expectRagEval(() ->
                new RagEvalValidator(store, "structural").validate(List.of(question)));
        require(error.getMessage().contains("факт"),
                "сообщение: " + error.getMessage());
    }

    private static RagEvalQuestion question(String id, String source, String chunkId,
                                            String anchor, List<List<String>> facts) {
        return new RagEvalQuestion(id, "Вопрос " + id + "?", source, chunkId, anchor,
                "Ожидание " + id, facts);
    }

    private static FakeStore store(IndexedChunk... chunks) {
        FakeStore store = new FakeStore();
        store.chunks.put("structural", List.of(chunks));
        return store;
    }

    private static IndexedChunk chunk(String id, String source, String text) {
        return new IndexedChunk("structural", source, "book.md", "Раздел 1",
                id, 0, text, text.length());
    }

    private static RagEvalException expectRagEval(Runnable action) {
        try {
            action.run();
            throw new AssertionError("ожидалась RagEvalException");
        } catch (RagEvalException e) {
            return e;
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static final class FakeStore implements DocumentIndexStore {

        final Map<String, List<IndexedChunk>> chunks = new LinkedHashMap<>();

        @Override
        public void replaceStrategy(String strategy, List<IndexedChunk> strategyChunks,
                                    List<float[]> vectors, String model, int dim) {
            throw new UnsupportedOperationException("валидатор не должен писать в индекс");
        }

        @Override
        public List<IndexedChunk> readChunks(String strategy) {
            return chunks.getOrDefault(strategy, List.of());
        }

        @Override
        public List<float[]> readVectors(String strategy) {
            return List.of();
        }

        @Override
        public StrategyMeta meta(String strategy) {
            return null;
        }

        @Override
        public boolean hasStrategy(String strategy) {
            return chunks.containsKey(strategy);
        }
    }
}
