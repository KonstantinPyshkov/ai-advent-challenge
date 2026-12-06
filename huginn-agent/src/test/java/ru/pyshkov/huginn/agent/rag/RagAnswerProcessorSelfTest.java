package ru.pyshkov.huginn.agent.rag;

import java.util.AbstractList;
import java.util.Iterator;
import java.util.List;

/** Самотест процессора: очистка ответа, источники, сверка и отказы. */
public final class RagAnswerProcessorSelfTest {

    private static final RagAnswerProcessor PROCESSOR = new RagAnswerProcessor();
    private static final List<ScoredChunk> CONTEXT = List.of(
            new ScoredChunk("c1", "structural", "data/a.md", "A.md", "Глава 1",
                    "Москва основана в 1147 году. Город на реке.", 0.87));

    public static void main(String[] args) {
        sourcesAndQuotes();
        quoteWithoutSources();
        wrongIndex();
        sourceNotFound();
        noQuotes();
        refusal();
        noBlocks();
        fallbackOnFailure();
        memorySource();
        mixedSources();
        memoryQuoteIsNotCounted();
        memoryOnlySourcesRequiresNonEmptyMemoryList();
        System.out.println("RagAnswerProcessorSelfTest OK");
    }

    private static void sourcesAndQuotes() {
        String raw = """
                Москва основана в 1147 году.
                Источники:
                [1] data/a.md · Глава 1 · c1
                Цитаты:
                [1] «Москва основана в 1147 году»
                [1] «Москва заложена в 1147 году»
                """;
        RagAnswer answer = PROCESSOR.process(raw, CONTEXT);
        require("Москва основана в 1147 году.".equals(answer.answer()),
                "answer=" + answer.answer());
        require(!answer.answer().contains("Источники:"), "служебный блок остался в ответе");
        require(answer.sources().size() == 1, "sources=" + answer.sources().size());
        RagSource source = answer.sources().get(0);
        require(source.index() == 1 && "data/a.md".equals(source.source())
                        && "Глава 1".equals(source.section())
                        && "c1".equals(source.chunkId()),
                "source=" + source);
        require(source.score() == 0.87, "score=" + source.score());
        require(source.origin().isEmpty(), "origin=" + source.origin());
        require(answer.quotes().size() == 2, "quotes=" + answer.quotes().size());
        require(answer.verifiedCount() == 1 && answer.unverifiedCount() == 1,
                "verified=" + answer.verifiedCount() + "/" + answer.unverifiedCount());
        require(answer.quotes().get(0).verified(), "первая цитата не подтверждена");
        require(!answer.quotes().get(1).verified(), "пересказ подтверждён");
        require(RagCitationVerifier.NOT_FOUND_REASON.equals(answer.quotes().get(1).reason()),
                "reason=" + answer.quotes().get(1).reason());
        require(answer.sourcesPresent() && answer.quotesPresent(),
                "флаги наличия блоков");
        require(answer.parseError().isEmpty(), "parseError=" + answer.parseError());
        require(!answer.refusal(), "ложный отказ");
    }

    private static void quoteWithoutSources() {
        String raw = """
                Москва основана в 1147 году.
                Цитаты:
                [1] «Москва основана в 1147 году»
                """;
        RagAnswer answer = PROCESSOR.process(raw, CONTEXT);
        require(!answer.sourcesPresent(), "sourcesPresent=true без блока источников");
        require(answer.quotesPresent(), "quotesPresent=false с цитатой");
        require(answer.verifiedCount() == 1, "verified=" + answer.verifiedCount());
        require("data/a.md".equals(answer.quotes().get(0).source()),
                "источник цитаты: " + answer.quotes().get(0).source());
    }

    private static void wrongIndex() {
        String raw = """
                Ответ.
                Цитаты:
                [9] «Москва основана в 1147 году»
                """;
        RagAnswer answer = PROCESSOR.process(raw, CONTEXT);
        require(answer.quotes().size() == 1, "quotes=" + answer.quotes().size());
        require(!answer.quotes().get(0).verified(), "цитата с неверным индексом подтверждена");
        require("источник не найден".equals(answer.quotes().get(0).reason()),
                "reason=" + answer.quotes().get(0).reason());
        require(answer.unverifiedCount() == 1, "unverified=" + answer.unverifiedCount());
    }

    private static void sourceNotFound() {
        String raw = """
                Ответ.
                Источники:
                [7] data/x.md · Раздел · missing
                Цитаты:
                [7] «Москва основана в 1147 году»
                """;
        RagAnswer answer = PROCESSOR.process(raw, CONTEXT);
        require(answer.sources().size() == 1, "source не сохранён");
        require("data/x.md".equals(answer.sources().get(0).source()),
                "source=" + answer.sources().get(0).source());
        require(answer.sources().get(0).score() == 0.0, "лишний score");
        require(!answer.quotes().get(0).verified(), "цитата без чанка подтверждена");
        require("источник не найден".equals(answer.quotes().get(0).reason()),
                "reason=" + answer.quotes().get(0).reason());
    }

    private static void noQuotes() {
        String raw = """
                Ответ.
                Источники:
                [1] data/a.md · Глава 1 · c1
                """;
        RagAnswer answer = PROCESSOR.process(raw, CONTEXT);
        require(answer.sourcesPresent(), "sourcesPresent=false");
        require(!answer.quotesPresent(), "quotesPresent=true без цитат");
        require(answer.quotes().isEmpty(), "появились цитаты");
        require(answer.verifiedCount() == 0 && answer.unverifiedCount() == 0,
                "counts=" + answer.verifiedCount() + "/" + answer.unverifiedCount());
    }

    private static void refusal() {
        RagAnswer answer = PROCESSOR.process(RagPromptBuilder.CITATIONS_REFUSAL, CONTEXT);
        require(answer.refusal(), "отказ не распознан");
        require("no-answer".equals(answer.refusalReason()),
                "reason=" + answer.refusalReason());
        require(answer.answer().equals(RagPromptBuilder.CITATIONS_REFUSAL),
                "answer=" + answer.answer());
        require(answer.sources().isEmpty() && answer.quotes().isEmpty(),
                "у отказа есть блоки");
        require(!answer.sourcesPresent() && !answer.quotesPresent(), "флаги отказа");
    }

    private static void noBlocks() {
        RagAnswer answer = PROCESSOR.process("Просто текст без блоков.", CONTEXT);
        require("Просто текст без блоков.".equals(answer.answer()), "answer=" + answer.answer());
        require(answer.sources().isEmpty() && answer.quotes().isEmpty(), "лишние блоки");
        require(answer.parseError().isEmpty(), "parseError=" + answer.parseError());
    }

    private static void fallbackOnFailure() {
        List<ScoredChunk> broken = new AbstractList<>() {
            @Override
            public ScoredChunk get(int index) {
                throw new IllegalStateException("boom");
            }

            @Override
            public int size() {
                return 1;
            }

            @Override
            public Iterator<ScoredChunk> iterator() {
                throw new IllegalStateException("boom");
            }
        };
        RagAnswer answer = PROCESSOR.process("Просто ответ.", broken);
        require("Просто ответ.".equals(answer.answer()), "fallback answer=" + answer.answer());
        require(answer.parseError().startsWith("Не удалось разобрать ответ"),
                "parseError=" + answer.parseError());
        require(answer.parseError().contains("boom"), "parseError=" + answer.parseError());
        require(answer.sources().isEmpty() && answer.quotes().isEmpty(), "блоки при сбое");
    }

    private static void memorySource() {
        String raw = """
                Цель — собрать отчёт.
                Источники:
                [M] память задачи · цель
                """;
        RagAnswer answer = PROCESSOR.process(raw, CONTEXT);
        require("Цель — собрать отчёт.".equals(answer.answer()), "answer=" + answer.answer());
        require(answer.sources().size() == 1, "sources=" + answer.sources().size());
        RagSource source = answer.sources().get(0);
        require(source.index() < 0, "memory index=" + source.index());
        require("память задачи".equals(source.source()), "source=" + source.source());
        require("цель".equals(source.section()), "section=" + source.section());
        require(source.chunkId().isEmpty(), "chunkId=" + source.chunkId());
        require(source.score() == 0.0, "score=" + source.score());
        require(RagSource.ORIGIN_MEMORY.equals(source.origin()), "origin=" + source.origin());
        require(answer.sourcesPresent(), "sourcesPresent=false");
        require(!answer.quotesPresent(), "quotesPresent=true");
        require(answer.verifiedCount() == 0 && answer.unverifiedCount() == 0,
                "counts=" + answer.verifiedCount() + "/" + answer.unverifiedCount());
        require(answer.memoryOnlySources(), "memoryOnlySources=false");

        RagAnswer chunkKey = PROCESSOR.process("""
                Ответ.
                Источники:
                [M] память задачи · c1
                """, CONTEXT);
        require(chunkKey.sources().get(0).chunkId().isEmpty(),
                "memory-источник подставил chunkId: " + chunkKey.sources().get(0));
        require(chunkKey.sources().get(0).score() == 0.0,
                "memory-источник получил score чанка");
    }

    private static void mixedSources() {
        String raw = """
                Ответ по фрагменту и памяти.
                Источники:
                [1] data/a.md · Глава 1 · c1
                [M] память задачи · цель
                Цитаты:
                [1] «Москва основана в 1147 году»
                """;
        RagAnswer answer = PROCESSOR.process(raw, CONTEXT);
        require(answer.sources().size() == 2, "sources=" + answer.sources().size());
        require(answer.sources().get(0).index() == 1, "документный индекс изменён");
        require(answer.sources().get(0).origin().isEmpty(),
                "origin документа: " + answer.sources().get(0).origin());
        require(answer.sources().get(1).index() < 0, "memory-индекс не отрицательный");
        require(RagSource.ORIGIN_MEMORY.equals(answer.sources().get(1).origin()),
                "origin памяти: " + answer.sources().get(1).origin());
        require(answer.quotes().size() == 1 && answer.verifiedCount() == 1,
                "цитаты документа: " + answer.quotes().size()
                        + "/" + answer.verifiedCount());
        require(!answer.memoryOnlySources(), "смешанные источники названы memory-only");
    }

    private static void memoryQuoteIsNotCounted() {
        String raw = """
                Ответ из памяти.
                Источники:
                [M] память задачи · цель
                Цитаты:
                [M] «Цель — собрать отчёт»
                """;
        RagAnswer answer = PROCESSOR.process(raw, CONTEXT);
        require(answer.quotes().isEmpty(), "memory-цитата попала в quotes");
        require(answer.verifiedCount() == 0 && answer.unverifiedCount() == 0,
                "counts=" + answer.verifiedCount() + "/" + answer.unverifiedCount());
        require(answer.parseError().contains("цитата на память задачи пропущена"),
                "parseError=" + answer.parseError());
        require(answer.memoryOnlySources(), "memoryOnlySources=false");
    }

    private static void memoryOnlySourcesRequiresNonEmptyMemoryList() {
        require(!RagAnswer.refusal("Не знаю.", "no-answer").memoryOnlySources(),
                "отказ назван memory-only");
        require(!new RagAnswer("Текст.", false, "", List.of(), List.of(), 0, 0,
                        false, false, "").memoryOnlySources(),
                "пустой список источников назван memory-only");
        RagSource document = new RagSource(1, "data/a.md", "Глава 1", "c1", 0.5, "");
        require(!new RagAnswer("Текст.", false, "", List.of(document), List.of(), 0, 0,
                        true, false, "").memoryOnlySources(),
                "документный источник назван memory-only");
        RagSource memory = new RagSource(-1, "память задачи", "цель", "", 0.0,
                RagSource.ORIGIN_MEMORY);
        require(new RagAnswer("Текст.", false, "", List.of(memory), List.of(), 0, 0,
                        true, false, "").memoryOnlySources(),
                "memory-источник не распознан");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
