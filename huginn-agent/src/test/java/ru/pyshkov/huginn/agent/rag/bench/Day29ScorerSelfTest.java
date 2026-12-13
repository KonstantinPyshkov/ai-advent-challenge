package ru.pyshkov.huginn.agent.rag.bench;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.pyshkov.huginn.agent.rag.RagPromptBuilder;
import ru.pyshkov.huginn.agent.rag.ScoredChunk;

import java.util.List;

/** Самотест оценки ответа Дня 29: факты, отказ, битый JSON. */
public final class Day29ScorerSelfTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SOURCE = "book.md";
    private static final String SECTION = "Раздел 1";
    private static final String TEXT = "На копейках был изображён всадник с копьём. "
            + "Монету в четверть копейки называли полушкой.";
    private static final ScoredChunk CHUNK = new ScoredChunk("c1", "structural",
            SOURCE, "book", SECTION, TEXT, 0.9);
    private static final List<ScoredChunk> CHUNKS = List.of(CHUNK);
    private static final List<List<String>> FACTS = List.of(
            List.of("всадник с копьём", "всадника с копьём"),
            List.of("полушка", "полушку", "полушкой"));

    public static void main(String[] args) {
        allFacts();
        partialFacts();
        refusal();
        brokenJson();
        invalidCitation();
        contentCorrectWithoutSchema();
        emptyAnswer();
        normalization();
        System.out.println("Day29ScorerSelfTest OK");
    }

    private static void allFacts() {
        Day29Scorer.Score score = new Day29Scorer().score(
                answer("На копейках был всадник с копьём, полушка — четверть копейки."),
                CHUNKS, FACTS);
        require(score.valid(), "allFacts: valid " + score.errors());
        require(!score.refused(), "allFacts: refused");
        require(score.correct(), "allFacts: correct");
        require(score.contentCorrect(), "allFacts: contentCorrect");
        require(score.sources().size() == 1, "allFacts: sources");
        require(score.citations().size() == 1, "allFacts: citations");
    }

    private static void partialFacts() {
        Day29Scorer.Score score = new Day29Scorer().score(
                answer("На копейках был всадник с копьём."), CHUNKS, FACTS);
        require(score.valid(), "partial: valid " + score.errors());
        require(!score.correct(), "partial: correct должен быть false");
        require(!score.contentCorrect(), "partial: contentCorrect");
        require(Day29Scorer.factsPresent(score.answer(), FACTS) == false,
                "partial: factsPresent");
    }

    private static void refusal() {
        Day29Scorer.Score score = new Day29Scorer().score(refusalJson(), CHUNKS, FACTS);
        require(score.valid(), "refusal: valid " + score.errors());
        require(score.refused(), "refusal: refused");
        require(!score.correct(), "refusal: correct");
        require(!score.contentCorrect(), "refusal: contentCorrect");
        require(score.answer().startsWith("Не знаю"), "refusal: answer");
    }

    private static void brokenJson() {
        Day29Scorer.Score score = new Day29Scorer().score("не json", CHUNKS, FACTS);
        require(!score.valid(), "broken: valid");
        require(!score.refused(), "broken: refused");
        require(!score.correct(), "broken: correct");
        require(!score.contentCorrect(), "broken: contentCorrect");
        require(!score.errors().isEmpty(), "broken: errors пуст");
    }

    private static void invalidCitation() {
        ObjectNode node = base("На копейках был всадник с копьём.");
        node.putArray("citations").addObject().put("n", 1)
                .put("quote", "цитаты нет в тексте");
        Day29Scorer.Score score = new Day29Scorer().score(node.toString(), CHUNKS,
                FACTS);
        require(!score.valid(), "invalid citation: valid");
        require(score.errors().stream().anyMatch(error -> error.contains("цитата")),
                "invalid citation: errors " + score.errors());
    }

    private static void contentCorrectWithoutSchema() {
        ObjectNode node = base("На копейках был всадник с копьём, "
                + "полушка — четверть копейки.");
        // Источник есть, цитат нет: схема невалидна, но ответ по фактам верен.
        Day29Scorer.Score score = new Day29Scorer().score(node.toString(), CHUNKS,
                FACTS);
        require(!score.valid(), "content invalid: valid");
        require(!score.refused(), "content invalid: refused");
        require(!score.correct(), "content invalid: строгий correct должен быть false");
        require(score.contentCorrect(),
                "content invalid: contentCorrect должен быть true");
        require(score.errors().stream().anyMatch(error -> error.contains("цитат")),
                "content invalid: errors " + score.errors());
    }

    private static void emptyAnswer() {
        Day29Scorer.Score score = new Day29Scorer().score(null, CHUNKS, FACTS);
        require(!score.valid(), "empty answer: valid");
        require(!score.correct(), "empty answer: correct");
    }

    private static void normalization() {
        Day29Scorer.Score score = new Day29Scorer().score(
                answer("ВСАДНИК С КОПЬЁМ и ПОЛУШКОЙ."), CHUNKS, FACTS);
        require(score.correct(), "normalization: correct " + score.errors());
        require(score.contentCorrect(), "normalization: contentCorrect");
        require(Day29Scorer.factsPresent("Всадник с копьём и полушкой", FACTS),
                "normalization: factsPresent");
        require(!Day29Scorer.factsPresent("нет фактов", FACTS),
                "normalization: пустые факты");
    }

    private static String answer(String text) {
        ObjectNode node = base(text);
        node.putArray("citations").addObject().put("n", 1)
                .put("quote", "всадник с копьём");
        return node.toString();
    }

    private static ObjectNode base(String text) {
        ObjectNode node = JSON.createObjectNode();
        node.put("answer", text);
        node.put("refused", false);
        ObjectNode source = node.putArray("sources").addObject();
        source.put("n", 1);
        source.put("source", SOURCE);
        source.put("section", SECTION);
        source.put("chunkId", "c1");
        return node;
    }

    private static String refusalJson() {
        ObjectNode node = JSON.createObjectNode();
        node.put("answer", RagPromptBuilder.CITATIONS_REFUSAL);
        node.put("refused", true);
        node.putArray("sources");
        node.putArray("citations");
        return node.toString();
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
