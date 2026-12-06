package ru.pyshkov.huginn.agent.rag;

/** Самотест парсера источников и цитат. */
public final class RagCitationParserSelfTest {

    public static void main(String[] args) {
        fullAnswer();
        withoutBlocks();
        refusal();
        separatorVariants();
        quoteVariants();
        brokenLinesAreSkipped();
        answerPrefixes();
        codeFencesRemoved();
        memorySources();
        mixedSources();
        memoryQuoteIsSkipped();
        brokenMemorySourceIsReported();
        System.out.println("RagCitationParserSelfTest OK");
    }

    private static void fullAnswer() {
        String raw = """
                Ответ: Москва основана в 1147 году.

                Источники:
                - [1] data/a.md · Глава 1 · c1
                [2] data/b.md · Глава 2 · c2

                Цитаты:
                [1] «Москва основана в 1147 году»
                - [2] «Второй текст»
                """;
        RagCitationParser.Parsed parsed = RagCitationParser.parse(raw);
        require("Москва основана в 1147 году.".equals(parsed.answer()),
                "answer=" + parsed.answer());
        require(parsed.sources().size() == 2, "sources=" + parsed.sources().size());
        require(parsed.quotes().size() == 2, "quotes=" + parsed.quotes().size());
        require(!parsed.refusal(), "ложный отказ");
        require(parsed.error().isEmpty(), "error=" + parsed.error());

        RagCitationParser.ParsedSource first = parsed.sources().get(0);
        require(first.index() == 1 && "data/a.md".equals(first.source())
                        && "Глава 1".equals(first.section()) && "c1".equals(first.chunkId()),
                "первый источник: " + first);
        RagCitationParser.ParsedQuote quote = parsed.quotes().get(0);
        require(quote.index() == 1 && quote.sourceIndex() == 1
                        && "Москва основана в 1147 году".equals(quote.text()),
                "первая цитата: " + quote);
        require(parsed.quotes().get(1).index() == 2
                        && parsed.quotes().get(1).sourceIndex() == 2,
                "порядковый номер цитаты: " + parsed.quotes().get(1));
    }

    private static void withoutBlocks() {
        RagCitationParser.Parsed parsed = RagCitationParser.parse("Просто ответ без блоков.");
        require("Просто ответ без блоков.".equals(parsed.answer()), "answer=" + parsed.answer());
        require(parsed.sources().isEmpty(), "появились источники");
        require(parsed.quotes().isEmpty(), "появились цитаты");
        require(!parsed.refusal(), "ложный отказ");
        require(parsed.error().isEmpty(), "error=" + parsed.error());

        RagCitationParser.Parsed empty = RagCitationParser.parse(null);
        require(empty.answer().isEmpty() && empty.sources().isEmpty(),
                "null не дал пустой ответ");
    }

    private static void refusal() {
        RagCitationParser.Parsed parsed =
                RagCitationParser.parse(RagPromptBuilder.CITATIONS_REFUSAL);
        require(parsed.refusal(), "отказ не распознан");
        require(parsed.answer().startsWith("Не знаю"), "answer=" + parsed.answer());
        require(parsed.sources().isEmpty() && parsed.quotes().isEmpty(),
                "у отказа появились блоки");
    }

    private static void separatorVariants() {
        RagCitationParser.Parsed parsed = RagCitationParser.parse("""
                Ответ.
                Источники:
                [1] data/a.md | Глава 1 | c1
                [2] data/b.md — Глава 2 — c2
                Цитаты:
                [1] "первая"
                """);
        require(parsed.sources().size() == 2, "sources=" + parsed.sources().size());
        require("data/a.md".equals(parsed.sources().get(0).source())
                        && "c1".equals(parsed.sources().get(0).chunkId()),
                "источник с |: " + parsed.sources().get(0));
        require("data/b.md".equals(parsed.sources().get(1).source())
                        && "Глава 2".equals(parsed.sources().get(1).section())
                        && "c2".equals(parsed.sources().get(1).chunkId()),
                "источник с —: " + parsed.sources().get(1));
    }

    private static void quoteVariants() {
        RagCitationParser.Parsed parsed = RagCitationParser.parse("""
                Ответ.
                Цитаты:
                [1] «первая»
                [2] "вторая"
                [3] “третья”
                """);
        require(parsed.quotes().size() == 3, "quotes=" + parsed.quotes().size());
        require("первая".equals(parsed.quotes().get(0).text()), "«»");
        require("вторая".equals(parsed.quotes().get(1).text()), "\"\"");
        require("третья".equals(parsed.quotes().get(2).text()), "“”");
    }

    private static void brokenLinesAreSkipped() {
        RagCitationParser.Parsed parsed = RagCitationParser.parse("""
                Ответ.
                Источники:
                мусор без номера
                [1] data/a.md · Глава · c1
                Цитаты:
                [1] без кавычек
                [2] «нормальная»
                """);
        require(parsed.sources().size() == 1, "sources=" + parsed.sources().size());
        require(parsed.quotes().size() == 1, "quotes=" + parsed.quotes().size());
        require(!parsed.error().isEmpty(), "нет описания пропущенных строк");
        require(parsed.error().contains("не разобран"), "error=" + parsed.error());
        require(parsed.error().contains("не разобрана"), "error=" + parsed.error());
    }

    private static void answerPrefixes() {
        RagCitationParser.Parsed lower = RagCitationParser.parse("Ответ: текст ответа");
        require("текст ответа".equals(lower.answer()), "Ответ: не убран: " + lower.answer());
        RagCitationParser.Parsed upper = RagCitationParser.parse("ОТВЕТ: текст ответа");
        require("текст ответа".equals(upper.answer()), "ОТВЕТ: не убран: " + upper.answer());
    }

    private static void codeFencesRemoved() {
        RagCitationParser.Parsed wrapped = RagCitationParser.parse("""
                ```text
                Ответ модели.
                ```
                Источники:
                [1] data/a.md · Глава · c1
                Цитаты:
                [1] «Ответ модели.»
                """);
        require("Ответ модели.".equals(wrapped.answer()),
                "```text/``` не убраны: " + wrapped.answer());
        require(!wrapped.answer().contains("```"), "ограждение осталось в ответе");
        require("Ответ модели.".equals(wrapped.quotes().get(0).text()),
                "цитата изменена: " + wrapped.quotes().get(0).text());

        RagCitationParser.Parsed java = RagCitationParser.parse("""
                Ответ.
                ```java
                int x = 1;
                ```
                Продолжение.
                """);
        require("Ответ.\nint x = 1;\nПродолжение.".equals(java.answer()),
                "```java/``` не убраны или потерян код: " + java.answer());
        require(java.answer().contains("int x = 1;"), "содержимое кода потеряно");
    }

    private static void memorySources() {
        RagCitationParser.Parsed parsed = RagCitationParser.parse("""
                Ответ по памяти.
                Источники:
                [M] память задачи · цель
                - [M] память задачи · ограничение
                """);
        require(parsed.sources().size() == 2, "sources=" + parsed.sources().size());
        RagCitationParser.ParsedSource first = parsed.sources().get(0);
        require(first.memory(), "memory=false");
        require(first.index() < 0, "memory index=" + first.index());
        require("память задачи".equals(first.source()), "source=" + first.source());
        require("цель".equals(first.section()), "section=" + first.section());
        require(first.chunkId().isEmpty(), "chunkId=" + first.chunkId());
        RagCitationParser.ParsedSource second = parsed.sources().get(1);
        require(second.memory(), "второй memory=false");
        require(second.index() < 0 && second.index() != first.index(),
                "индексы памяти не уникальны: " + first.index() + "/" + second.index());
        require("ограничение".equals(second.section()), "section=" + second.section());
        require(parsed.error().isEmpty(), "error=" + parsed.error());
    }

    private static void mixedSources() {
        RagCitationParser.Parsed parsed = RagCitationParser.parse("""
                Ответ.
                Источники:
                [1] data/a.md · Глава 1 · c1
                [M] память задачи · цель
                Цитаты:
                [1] «Москва основана в 1147 году»
                """);
        require(parsed.sources().size() == 2, "sources=" + parsed.sources().size());
        require(!parsed.sources().get(0).memory(), "документный источник помечен памятью");
        require(parsed.sources().get(0).index() == 1, "документный индекс изменён");
        require(parsed.sources().get(1).memory(), "memory-источник не распознан");
        require(parsed.sources().get(1).index() < 0, "memory-индекс не отрицательный");
        require(parsed.quotes().size() == 1, "quotes=" + parsed.quotes().size());
        require(parsed.error().isEmpty(), "error=" + parsed.error());
    }

    private static void memoryQuoteIsSkipped() {
        RagCitationParser.Parsed parsed = RagCitationParser.parse("""
                Ответ из памяти.
                Источники:
                [M] память задачи · цель
                Цитаты:
                [M] «Цель — собрать отчёт»
                """);
        require(parsed.quotes().isEmpty(), "memory-цитата попала в цитаты");
        require(parsed.error().contains("цитата на память задачи пропущена"),
                "error=" + parsed.error());
        require(parsed.sources().size() == 1 && parsed.sources().get(0).memory(),
                "memory-источник потерян");
    }

    private static void brokenMemorySourceIsReported() {
        RagCitationParser.Parsed parsed = RagCitationParser.parse("""
                Ответ.
                Источники:
                [M] память задачи
                """);
        require(parsed.sources().isEmpty(), "битый memory-источник принят");
        require(parsed.error().contains("не разобран источник памяти"),
                "error=" + parsed.error());
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
