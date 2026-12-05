package ru.pyshkov.huginn.agent.rag;

import ru.pyshkov.huginn.agent.index.IndexedChunk;

import java.util.ArrayList;
import java.util.List;

/** Самотест {@link Bm25Index}: идентификаторы, словоформы, пустая выдача, лимит, tie-break. */
public final class Bm25IndexSelfTest {

    public static void main(String[] args) {
        exactIdentifierComesFirst();
        russianWordFormMatches();
        noMatchesGivesEmptyResult();
        limitIsApplied();
        equalScoresAreOrderedByChunkId();
        technicalRareFilterKeepsPreciseTokens();
        sizeFollowsChunks();
        System.out.println("Bm25IndexSelfTest OK");
    }

    private static void exactIdentifierComesFirst() {
        Bm25Index index = Bm25Index.build(List.of(
                chunk("c1", "Метод collectToolCalls собирает вызовы инструментов."),
                chunk("c2", "Инструменты вызываются из адаптера Ollama."),
                chunk("c3", "Собирает вызовы из потокового ответа.")));
        List<Bm25Index.Hit> hits = index.search("collectToolCalls", 5);
        require(!hits.isEmpty(), "нет совпадений по идентификатору");
        require("c1".equals(hits.get(0).chunk().chunkId()),
                "первым найден " + hits.get(0).chunk().chunkId());
        require(hits.get(0).score() > 0, "score не положительный");
    }

    private static void russianWordFormMatches() {
        Bm25Index index = Bm25Index.build(List.of(
                chunk("c1", "Крепость Морозова основана в древности."),
                chunk("c2", "Совсем другой текст про корабли.")));
        List<Bm25Index.Hit> hits = index.search("крепости", 5);
        require(hits.size() == 1, "совпадений: " + hits.size());
        require("c1".equals(hits.get(0).chunk().chunkId()),
                "найден " + hits.get(0).chunk().chunkId());
    }

    private static void noMatchesGivesEmptyResult() {
        Bm25Index index = Bm25Index.build(List.of(
                chunk("c1", "Москва и крепость"),
                chunk("c2", "Санкт-Петербург")));
        require(index.search("зебра", 5).isEmpty(), "нашлось лишнее");
        require(index.search("", 5).isEmpty(), "пустой запрос дал выдачу");
        require(index.search("москва", 0).isEmpty(), "нулевой лимит дал выдачу");
    }

    private static void limitIsApplied() {
        Bm25Index index = Bm25Index.build(List.of(
                chunk("c1", "Москва столица"),
                chunk("c2", "Москва древний город"),
                chunk("c3", "Москва и река")));
        require(index.search("москва", 2).size() == 2,
                "лимит не применён: " + index.search("москва", 2).size());
        require(index.search("москва", 10).size() == 3, "лимит больше выдачи");
    }

    private static void equalScoresAreOrderedByChunkId() {
        Bm25Index index = Bm25Index.build(List.of(
                chunk("b", "Москва столица"),
                chunk("a", "Москва столица")));
        List<Bm25Index.Hit> hits = index.search("москва", 5);
        require(hits.size() == 2, "совпадений: " + hits.size());
        require("a".equals(hits.get(0).chunk().chunkId()),
                "tie-break нарушен: " + hits.get(0).chunk().chunkId());
        require("b".equals(hits.get(1).chunk().chunkId()),
                "tie-break нарушен: " + hits.get(1).chunk().chunkId());
        require(hits.get(0).score() == hits.get(1).score(), "оценки должны быть равны");
    }

    private static void technicalRareFilterKeepsPreciseTokens() {
        List<IndexedChunk> chunks = new ArrayList<>();
        chunks.add(chunk("c1", "В запросе Ollama передаются tool_calls и версия 0.1.11."));
        chunks.add(chunk("c2", "Ollama adapter description."));
        chunks.add(chunk("c3", "Ollama and docker words."));
        for (int number = 4; number <= 10; number++) {
            chunks.add(chunk("c" + number, "Обычный книжный текст про крепость и город."));
        }
        Bm25Index index = Bm25Index.build(chunks);

        assertOnlyChunk(index.search("tool_calls", 5, true), "c1", "tool_calls");
        assertOnlyChunk(index.search("0.1.11", 5, true), "c1", "0.1.11");
        assertOnlyChunk(index.search("AgentEvent", 5, true), null, "нет совпадений");

        require(index.search("ollama", 5, true).isEmpty(),
                "частый ollama прошёл фильтр: " + index.search("ollama", 5, true).size());
        require(index.search("ollama", 5).size() == 3,
                "без фильтра ollama должен находить 3 чанка");
        require(index.search("крепость город", 5, true).isEmpty(),
                "русские слова прошли фильтр");
        require(!index.search("крепость", 5).isEmpty(),
                "без фильтра русское слово не найдено");
        require(index.search("tool_calls", 5, true).size()
                <= index.search("tool_calls", 5).size(), "фильтр расширил выдачу");
    }

    private static void assertOnlyChunk(List<Bm25Index.Hit> hits, String chunkId,
                                        String query) {
        if (chunkId == null) {
            require(hits.isEmpty(), query + ": ожидалась пустая выдача, получено " + hits.size());
            return;
        }
        require(hits.size() == 1, query + ": совпадений " + hits.size());
        require(chunkId.equals(hits.get(0).chunk().chunkId()),
                query + ": найден " + hits.get(0).chunk().chunkId());
        require(hits.get(0).score() > 0, query + ": score не положительный");
    }

    private static void sizeFollowsChunks() {
        require(Bm25Index.build(List.of()).size() == 0, "пустой индекс не пуст");
        List<IndexedChunk> chunks = new ArrayList<>();
        chunks.add(chunk("c1", "текст"));
        chunks.add(null);
        require(Bm25Index.build(chunks).size() == 1, "null не пропущен");
    }

    private static IndexedChunk chunk(String id, String text) {
        return new IndexedChunk("structural", "doc.md", "doc.md", "Раздел", id, 0,
                text, text.length());
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
