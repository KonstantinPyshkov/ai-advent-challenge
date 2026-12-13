package ru.pyshkov.huginn.agent.rag.bench;

import ru.pyshkov.huginn.agent.rag.RagPromptBuilder;
import ru.pyshkov.huginn.agent.rag.RagText;
import ru.pyshkov.huginn.agent.rag.ScoredChunk;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Самотест построителя JSON-промпта Дня 29. */
public final class Day29PromptBuilderSelfTest {

    public static void main(String[] args) {
        counts();
        templates();
        emptyChunks();
        System.out.println("Day29PromptBuilderSelfTest OK");
    }

    private static void counts() {
        Day29Template t1 = template("t1");
        Day29PromptBuilder builder = new Day29PromptBuilder();
        List<ScoredChunk> chunks = chunks(5);

        Day29PromptBuilder.Prompt small = builder.build(t1, chunks, 1024, 400);
        require(small.includedChunks() == 1,
                "1024: фрагментов " + small.includedChunks());
        require(small.truncated(), "1024: truncated");
        require(small.text().contains("chunk_id: c1"), "1024: нет первого фрагмента");
        require(!small.text().contains("chunk_id: c2"), "1024: второй фрагмент лишний");

        Day29PromptBuilder.Prompt middle = builder.build(t1, chunks, 2048, 400);
        require(middle.includedChunks() >= 3 && middle.includedChunks() <= 5,
                "2048: фрагментов " + middle.includedChunks());
        require(middle.includedChunks() == 4,
                "2048: ожидалось ~4 фрагмента, получено " + middle.includedChunks());

        Day29PromptBuilder.Prompt large = builder.build(t1, chunks, 8192, 400);
        require(large.includedChunks() == 5,
                "8192: фрагментов " + large.includedChunks());
        require(!large.truncated(), "8192: truncated");

        require(Day29PromptBuilder.maxChars(1024, 400) == 1872,
                "maxChars(1024): " + Day29PromptBuilder.maxChars(1024, 400));
        require(Day29PromptBuilder.maxChars(2048, 400) == 4944,
                "maxChars(2048): " + Day29PromptBuilder.maxChars(2048, 400));
        require(Day29PromptBuilder.maxChars(8192, 400) == 23376,
                "maxChars(8192): " + Day29PromptBuilder.maxChars(8192, 400));
        require(Day29PromptBuilder.maxChars(300, 400) == 0, "maxChars(300)");
    }

    private static void templates() {
        Day29PromptBuilder builder = new Day29PromptBuilder();
        List<ScoredChunk> chunks = chunks(5);
        Day29Template t1 = template("t1");
        Day29Template t2 = template("t2");
        Day29Template t3 = template("t3");
        for (Day29Template template : List.of(t1, t2, t3)) {
            require(RagText.contains(template.instructions(),
                            RagPromptBuilder.CITATIONS_REFUSAL),
                    template.id() + ": нет фразы отказа");
            require(template.instructions().contains("\"sources\""),
                    template.id() + ": нет sources");
            require(template.instructions().contains("\"citations\""),
                    template.id() + ": нет citations");
            require(template.instructions().contains("chunkId"),
                    template.id() + ": нет chunkId");
            require(template.instructions().contains("\"answer\""),
                    template.id() + ": нет answer");
            Day29PromptBuilder.Prompt prompt = builder.build(template, chunks, 8192, 400);
            require(prompt.includedChunks() == 5,
                    template.id() + " 8192: фрагментов " + prompt.includedChunks());
            require(!prompt.truncated(), template.id() + " 8192: truncated");
            require(prompt.text().contains("Фрагменты:"),
                    template.id() + ": нет заголовка фрагментов");
            require(prompt.text().contains("[5] source:"),
                    template.id() + ": нет нумерации 5");
        }
        require(t3.instructions().length() < t1.instructions().length(),
                "T3 не короче T1: " + t3.instructions().length() + " vs "
                        + t1.instructions().length());
        require(t2.instructions().contains("Пример"),
                "T2 не содержит few-shot пример");
        require(t2.instructions().length() > t1.instructions().length(),
                "T2 не длиннее T1");
        require(t1.instructions().contains("строг") || t1.instructions().contains("JSON"),
                "T1 не описывает JSON");
    }

    private static void emptyChunks() {
        Day29Template t1 = template("t1");
        Day29PromptBuilder.Prompt prompt = new Day29PromptBuilder()
                .build(t1, List.of(), 8192, 400);
        require(prompt.includedChunks() == 0, "пустой контекст: фрагменты");
        require(!prompt.truncated(), "пустой контекст: truncated");
        require(prompt.text().contains("Фрагменты не переданы."),
                "пустой контекст: нет пометки");
        require(RagText.contains(prompt.text(), RagPromptBuilder.CITATIONS_REFUSAL),
                "пустой контекст: нет фразы отказа");
    }

    private static Day29Template template(String id) {
        Path path = Path.of("config/day29/rag-bench.json");
        require(Files.isRegularFile(path), "config/day29/rag-bench.json не создан");
        Day29Config config = new Day29ConfigLoader().load(path);
        require(config.configured(), "конфиг Дня 29: " + config.problem());
        Day29Template template = config.template(id);
        require(template != null, "нет шаблона " + id);
        return template;
    }

    private static List<ScoredChunk> chunks(int count) {
        List<ScoredChunk> chunks = new ArrayList<>(count);
        for (int index = 1; index <= count; index++) {
            String text = "Фрагмент " + index + ". " + "слово ".repeat(126);
            chunks.add(new ScoredChunk("c" + index, "structural", "src.md",
                    "book", "Раздел " + index, text, 0.90 - index * 0.01));
        }
        return chunks;
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
