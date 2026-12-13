package ru.pyshkov.huginn.agent.rag.control;

import ru.pyshkov.huginn.agent.rag.ScoredChunk;

import java.util.List;

/** Самотест строгой JSON-схемы ответа контрольного прогона. */
public final class RagControlSchemaSelfTest {

    private static final String SOURCE = "data/documents/book.md";
    private static final String SECTION = "Раздел 1";
    private static final List<ScoredChunk> CHUNKS = List.of(
            new ScoredChunk("c1", "structural", SOURCE, "book", SECTION,
                    "На копейках был изображён всадник с копьём. "
                            + "Полушка — четверть копейки.", 0.91),
            new ScoredChunk("c2", "structural", SOURCE, "book", "Раздел 2",
                    "Иван IV венчался на царство 16 января 1547 года.", 0.72));

    private static final RagControlSchema SCHEMA = new RagControlSchema();

    public static void main(String[] args) {
        valid();
        numericString();
        fenced();
        validRefusal();
        refusalWithoutArraysInvalid();
        refusalWithObject();
        refusalWithString();
        refusalWithSources();
        refusalWithCitations();
        noCitations();
        wrongSource();
        wrongSection();
        dashSection();
        unknownChunk();
        foreignQuote();
        invalidJson();
        refusalAnswerWithRefusedFalse();
        extraSourceSectionEmpty();
        System.out.println("RagControlSchemaSelfTest OK");
    }

    private static void valid() {
        RagControlSchema.Validation validation = SCHEMA.validate(json(
                "На копейках изображали всадника с копьём.", false), CHUNKS);
        require(validation.valid(), "valid: " + validation.errors());
        require(!validation.refused(), "valid: refused");
        require(validation.sources().size() == 1, "valid: sources");
        require(validation.citations().size() == 1, "valid: citations");
        require("c1".equals(validation.sources().get(0).chunkId()),
                "valid: chunkId " + validation.sources().get(0).chunkId());
    }

    private static void numericString() {
        String raw = "{\"answer\":\"Ответ.\",\"refused\":false,"
                + "\"sources\":[{\"n\":\"1\",\"source\":\"" + SOURCE
                + "\",\"section\":\"" + SECTION + "\",\"chunkId\":\"c1\"}],"
                + "\"citations\":[{\"n\":\"1\",\"quote\":\"всадник с копьём\"}]}";
        RagControlSchema.Validation validation = SCHEMA.validate(raw, CHUNKS);
        require(validation.valid(), "numeric string: " + validation.errors());
        require(validation.sources().get(0).n() == 1, "numeric string n");
    }

    private static void fenced() {
        String raw = "```json\n" + json("На копейках изображали всадника с копьём.",
                false) + "\n```";
        RagControlSchema.Validation validation = SCHEMA.validate(raw, CHUNKS);
        require(validation.valid(), "fenced: " + validation.errors());
    }

    private static void validRefusal() {
        RagControlSchema.Validation validation = SCHEMA.validate(
                "{\"answer\":\"Не знаю. В фрагментах нет ответа.\",\"refused\":true,"
                        + "\"sources\":[],\"citations\":[]}", CHUNKS);
        require(validation.valid(), "refusal: " + validation.errors());
        require(validation.refused(), "refusal: refused");
    }

    private static void refusalWithoutArraysInvalid() {
        RagControlSchema.Validation validation = SCHEMA.validate(
                "{\"answer\":\"Не знаю. В фрагментах нет ответа.\",\"refused\":true}",
                CHUNKS);
        require(!validation.valid(), "отказ без sources/citations признан валидным");
        require(validation.errors().stream().anyMatch(e -> e.contains("sources")
                        && e.contains("массивом")),
                "нет ошибки sources-массива: " + validation.errors());
        require(validation.errors().stream().anyMatch(e -> e.contains("citations")
                        && e.contains("массивом")),
                "нет ошибки citations-массива: " + validation.errors());
    }

    private static void refusalWithObject() {
        RagControlSchema.Validation validation = SCHEMA.validate(
                "{\"answer\":\"Не знаю.\",\"refused\":true,"
                        + "\"sources\":{},\"citations\":[]}", CHUNKS);
        require(!validation.valid(), "отказ с sources-объектом признан валидным");
        require(validation.errors().stream().anyMatch(e -> e.contains("sources")
                        && e.contains("массивом")),
                "нет ошибки sources-объекта: " + validation.errors());
    }

    private static void refusalWithString() {
        RagControlSchema.Validation validation = SCHEMA.validate(
                "{\"answer\":\"Не знаю.\",\"refused\":true,"
                        + "\"sources\":[],\"citations\":\"[]\"}", CHUNKS);
        require(!validation.valid(), "отказ с citations-строкой признан валидным");
        require(validation.errors().stream().anyMatch(e -> e.contains("citations")
                        && e.contains("массивом")),
                "нет ошибки citations-строки: " + validation.errors());
    }

    private static void refusalWithSources() {
        RagControlSchema.Validation validation = SCHEMA.validate(
                "{\"answer\":\"Не знаю.\",\"refused\":true,"
                        + "\"sources\":[{\"n\":1,\"source\":\"" + SOURCE
                        + "\",\"section\":\"\",\"chunkId\":\"c1\"}],"
                        + "\"citations\":[]}", CHUNKS);
        require(!validation.valid(), "refusal with sources признан валидным");
        require(validation.errors().stream().anyMatch(e -> e.contains("sources")
                        && e.contains("пустым массивом")),
                "нет ошибки «sources должен быть пустым массивом»: "
                        + validation.errors());
    }

    private static void refusalWithCitations() {
        RagControlSchema.Validation validation = SCHEMA.validate(
                "{\"answer\":\"Не знаю.\",\"refused\":true,"
                        + "\"sources\":[],\"citations\":[{\"n\":1,\"quote\":\"x\"}]}",
                CHUNKS);
        require(!validation.valid(), "refusal with citations признан валидным");
        require(validation.errors().stream().anyMatch(e -> e.contains("citations")
                        && e.contains("пустым массивом")),
                "нет ошибки «citations должен быть пустым массивом»: "
                        + validation.errors());
    }

    private static void noCitations() {
        RagControlSchema.Validation validation = SCHEMA.validate(
                "{\"answer\":\"Ответ.\",\"refused\":false,"
                        + "\"sources\":[{\"n\":1,\"source\":\"" + SOURCE
                        + "\",\"section\":\"" + SECTION + "\",\"chunkId\":\"c1\"}],"
                        + "\"citations\":[]}", CHUNKS);
        require(!validation.valid(), "без цитат схема валидна");
        require(validation.errors().stream().anyMatch(e -> e.contains("нет цитат")),
                "нет ошибки о цитатах: " + validation.errors());
    }

    private static void wrongSource() {
        RagControlSchema.Validation validation = SCHEMA.validate(
                "{\"answer\":\"Ответ.\",\"refused\":false,"
                        + "\"sources\":[{\"n\":1,\"source\":\"other.md\","
                        + "\"section\":\"" + SECTION + "\",\"chunkId\":\"c1\"}],"
                        + "\"citations\":[{\"n\":1,\"quote\":\"всадник с копьём\"}]}",
                CHUNKS);
        require(!validation.valid(), "чужой source признан валидным");
        require(validation.errors().stream().anyMatch(e -> e.contains("source")),
                "нет ошибки source: " + validation.errors());
    }

    private static void wrongSection() {
        RagControlSchema.Validation validation = SCHEMA.validate(
                "{\"answer\":\"Ответ.\",\"refused\":false,"
                        + "\"sources\":[{\"n\":1,\"source\":\"" + SOURCE
                        + "\",\"section\":\"Чужой раздел\",\"chunkId\":\"c1\"}],"
                        + "\"citations\":[{\"n\":1,\"quote\":\"всадник с копьём\"}]}",
                CHUNKS);
        require(!validation.valid(), "чужой section признан валидным");
    }

    private static void dashSection() {
        RagControlSchema.Validation validation = SCHEMA.validate(
                "{\"answer\":\"Ответ.\",\"refused\":false,"
                        + "\"sources\":[{\"n\":1,\"source\":\"" + SOURCE
                        + "\",\"section\":\"—\",\"chunkId\":\"c1\"}],"
                        + "\"citations\":[{\"n\":1,\"quote\":\"всадник с копьём\"}]}",
                CHUNKS);
        require(validation.valid(), "section=— должен считаться пустым: "
                + validation.errors());
        require(validation.sources().get(0).section().isEmpty(),
                "section=— не нормализован в пустую строку");
    }

    private static void unknownChunk() {
        RagControlSchema.Validation validation = SCHEMA.validate(
                "{\"answer\":\"Ответ.\",\"refused\":false,"
                        + "\"sources\":[{\"n\":1,\"source\":\"" + SOURCE
                        + "\",\"section\":\"\",\"chunkId\":\"c9\"}],"
                        + "\"citations\":[{\"n\":1,\"quote\":\"всадник с копьём\"}]}",
                CHUNKS);
        require(!validation.valid(), "неизвестный chunkId признан валидным");
        require(validation.errors().stream().anyMatch(e -> e.contains("chunkId")),
                "нет ошибки chunkId: " + validation.errors());
    }

    private static void foreignQuote() {
        RagControlSchema.Validation validation = SCHEMA.validate(
                "{\"answer\":\"Ответ.\",\"refused\":false,"
                        + "\"sources\":[{\"n\":1,\"source\":\"" + SOURCE
                        + "\",\"section\":\"\",\"chunkId\":\"c1\"}],"
                        + "\"citations\":[{\"n\":1,\"quote\":\"этой цитаты нет в тексте\"}]}",
                CHUNKS);
        require(!validation.valid(), "чужая цитата признана валидной");
        require(validation.errors().stream().anyMatch(e -> e.contains("цитата")),
                "нет ошибки цитаты: " + validation.errors());
    }

    private static void invalidJson() {
        RagControlSchema.Validation validation = SCHEMA.validate("{", CHUNKS);
        require(!validation.valid(), "битый JSON признан валидным");
        require(validation.errors().stream().anyMatch(e -> e.contains("JSON")),
                "нет ошибки JSON: " + validation.errors());
        RagControlSchema.Validation empty = SCHEMA.validate("  ", CHUNKS);
        require(!empty.valid(), "пустой ответ признан валидным");
    }

    private static void refusalAnswerWithRefusedFalse() {
        RagControlSchema.Validation validation = SCHEMA.validate(
                "{\"answer\":\"Не знаю.\",\"refused\":false,"
                        + "\"sources\":[{\"n\":1,\"source\":\"" + SOURCE
                        + "\",\"section\":\"\",\"chunkId\":\"c1\"}],"
                        + "\"citations\":[{\"n\":1,\"quote\":\"всадник с копьём\"}]}",
                CHUNKS);
        require(!validation.valid(), "отказ при refused=false признан валидным");
    }

    private static void extraSourceSectionEmpty() {
        RagControlSchema.Validation validation = SCHEMA.validate(
                "{\"answer\":\"Ответ.\",\"refused\":false,"
                        + "\"sources\":[{\"n\":1,\"source\":\"" + SOURCE
                        + "\",\"section\":\"\",\"chunkId\":\"c1\"},"
                        + "{\"n\":2,\"source\":\"" + SOURCE
                        + "\",\"section\":\"Раздел 2\",\"chunkId\":\"c2\"}],"
                        + "\"citations\":[{\"n\":1,\"quote\":\"всадник с копьём\"},"
                        + "{\"n\":2,\"quote\":\"16 января 1547\"}]}", CHUNKS);
        require(validation.valid(), "две секции: " + validation.errors());
        require(validation.citations().size() == 2, "две цитаты");
    }

    private static String json(String answer, boolean refused) {
        return "{\"answer\":\"" + answer + "\",\"refused\":" + refused + ","
                + "\"sources\":[{\"n\":1,\"source\":\"" + SOURCE
                + "\",\"section\":\"" + SECTION + "\",\"chunkId\":\"c1\"}],"
                + "\"citations\":[{\"n\":1,\"quote\":\"всадник с копьём\"}]}";
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
