package ru.pyshkov.huginn.agent.rag.control;

import ru.pyshkov.huginn.agent.rag.RagPromptBuilder;
import ru.pyshkov.huginn.agent.rag.ScoredChunk;

import java.util.ArrayList;
import java.util.List;

/** Самотест JSON-промпта контрольного прогона. */
public final class RagControlPromptBuilderSelfTest {

    public static void main(String[] args) {
        budget();
        allFiveWithoutOldLimit();
        truncatedWhenTight();
        emptySection();
        noFragments();
        System.out.println("RagControlPromptBuilderSelfTest OK");
    }

    private static void budget() {
        require(RagControlPromptBuilder.maxChars(8192, 600) == 22776,
                "maxChars(8192,600): " + RagControlPromptBuilder.maxChars(8192, 600));
        require(RagControlPromptBuilder.maxChars(600, 600) == 0,
                "maxChars(600,600) должен быть 0");
    }

    private static void allFiveWithoutOldLimit() {
        List<ScoredChunk> chunks = chunks(5, 1400);
        RagControlPromptBuilder.Prompt prompt = new RagControlPromptBuilder()
                .build(chunks, 8192, 600);
        require(prompt.includedChunks() == 5,
                "included: " + prompt.includedChunks());
        require(!prompt.truncated(), "промпт усечён при полном бюджете");
        require(prompt.text().length() > RagPromptBuilder.DEFAULT_MAX_CONTEXT_CHARS,
                "промпт не превысил старый лимит 6000: " + prompt.text().length());
        require(prompt.text().contains("[5] source:"), "в промпте нет пятого фрагмента");
        require(prompt.text().contains("chunk_id: c5"), "в промпте нет chunk_id пятого");
        require(prompt.text().contains("score:"), "в промпте нет score");
        require(prompt.text().contains("\"answer\""), "в промпте нет JSON answer");
        require(prompt.text().contains("\"refused\""), "в промпте нет JSON refused");
        require(prompt.text().contains("\"sources\""), "в промпте нет JSON sources");
        require(prompt.text().contains("\"citations\""), "в промпте нет JSON citations");
        require(prompt.text().contains(RagPromptBuilder.CITATIONS_REFUSAL),
                "в промпте нет точной фразы отказа");
        require(prompt.text().contains("1–3 источника"), "нет правила 1–3 источника");
        require(prompt.text().contains("1–3 дословные цитаты"), "нет правила 1–3 цитаты");
        require(prompt.text().contains("[N]"), "нет правила [N]");
    }

    private static void truncatedWhenTight() {
        List<ScoredChunk> chunks = chunks(5, 700);
        RagControlPromptBuilder.Prompt prompt = new RagControlPromptBuilder()
                .build(chunks, 1500, 600);
        require(prompt.truncated(), "при тесном бюджете нет truncated");
        require(prompt.includedChunks() > 0,
                "при тесном бюджете не вошёл ни один чанк");
        require(prompt.includedChunks() < 5,
                "при тесном бюджете вошли все чанки: " + prompt.includedChunks());
        require(prompt.text().contains(RagPromptBuilder.CITATIONS_REFUSAL),
                "в усечённом промпте потерялась инструкция");
        require(prompt.text().contains("Фрагменты:"),
                "при частичном усечении потерян блок фрагментов");
        require(prompt.text().length() <= RagControlPromptBuilder.maxChars(1500, 600)
                        + instructionSlack(prompt.text()),
                "текст промпта вышел за бюджет");
    }

    /** Инструкция не режется; бюджет проверяем по блоку фрагментов. */
    private static int instructionSlack(String text) {
        int marker = text.indexOf("Фрагменты:");
        return marker < 0 ? 0 : marker + "Фрагменты:\n".length();
    }

    private static void emptySection() {
        ScoredChunk chunk = new ScoredChunk("c1", "structural", "src.md", "title",
                "", "текст", 0.9);
        RagControlPromptBuilder.Prompt prompt = new RagControlPromptBuilder()
                .build(List.of(chunk), 8192, 600);
        require(prompt.includedChunks() == 1, "empty section: included");
        require(prompt.text().contains("section: ;"),
                "пустая секция не осталась пустой: " + prompt.text());
        require(!prompt.text().contains("section: —"),
                "в промпт попал маркер section: —");
    }

    private static void noFragments() {
        RagControlPromptBuilder.Prompt prompt = new RagControlPromptBuilder()
                .build(List.of(), 8192, 600);
        require(prompt.includedChunks() == 0, "без фрагментов included != 0");
        require(!prompt.truncated(), "без фрагментов truncated");
        require(prompt.text().contains("Фрагменты не переданы"),
                "нет пометки об отсутствии фрагментов");
        require(!prompt.text().contains("Фрагменты:\n"),
                "осталcя пустой блок «Фрагменты:»");

        RagControlPromptBuilder.Prompt tight = new RagControlPromptBuilder()
                .build(chunks(5, 700), 800, 600);
        require(tight.includedChunks() == 0,
                "при бюджете 600 вошли чанки: " + tight.includedChunks());
        require(tight.truncated(), "при нехватке бюджета нет truncated");
        require(tight.text().contains("Фрагменты не переданы"),
                "при нехватке бюджета нет NO_FRAGMENTS");
        require(!tight.text().contains("Фрагменты:\n"),
                "при нехватке бюджета остался пустой блок «Фрагменты:»");
    }

    private static List<ScoredChunk> chunks(int count, int chars) {
        List<ScoredChunk> chunks = new ArrayList<>(count);
        String text = "ф".repeat(chars);
        for (int index = 1; index <= count; index++) {
            chunks.add(new ScoredChunk("c" + index, "structural", "src.md", "title",
                    "section " + index, text, 0.9 - index * 0.01));
        }
        return chunks;
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
