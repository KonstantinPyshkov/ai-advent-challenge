package ru.pyshkov.huginn.agent.rag;

import java.util.List;
import java.util.Locale;

/** Самотест промптов RAG: фрагменты, источники, отсутствие контекста и обрезка. */
public final class RagPromptBuilderSelfTest {

    public static void main(String[] args) {
        withContextListsFragments();
        withoutContextHasNoFragments();
        truncatesOnlyFragmentText();
        defaultLimitTruncates();
        emptyChunksKeepInstruction();
        deterministic();
        rejectsTooSmallLimit();
        System.out.println("RagPromptBuilderSelfTest OK");
    }

    private static void withContextListsFragments() {
        RagPromptBuilder builder = new RagPromptBuilder();
        String prompt = builder.withContext(List.of(
                new ScoredChunk("c1", "structural", "data/a.md", "A.md", "Глава 1",
                        "Первый текст.", 0.87),
                new ScoredChunk("c2", "structural", "data/b.md", "B.md", "Глава 2",
                        "Второй текст.", 0.42)));

        require(prompt.contains(RagPromptBuilder.NO_ANSWER),
                "нет фразы об отсутствии ответа");
        require(prompt.contains("[1]") && prompt.contains("[2]"),
                "нет нумерации фрагментов");
        require(prompt.contains("data/a.md") && prompt.contains("A.md")
                        && prompt.contains("Глава 1") && prompt.contains("0.8700"),
                "нет метаданных первого фрагмента: " + prompt);
        require(prompt.contains("Первый текст.") && prompt.contains("Второй текст."),
                "нет текстов фрагментов");
        require(prompt.indexOf("[1]") < prompt.indexOf("[2]"),
                "нарушен порядок фрагментов");
        require(prompt.startsWith("Ты — ассистент"), "нет системной инструкции");
        require(prompt.contains("1–3 предложениями"), "нет ограничения длины ответа");
    }

    private static void withoutContextHasNoFragments() {
        String prompt = new RagPromptBuilder().withoutContext();
        require(prompt.contains("своим знаниям"), "нет ответа по своим знаниям");
        require(prompt.contains("1–3 предложениями"), "нет ограничения длины ответа");
        require(!prompt.contains("Фрагменты"), "в промпте есть заголовок фрагментов");
        require(!prompt.contains("Источник"), "в промпте есть источник");
        require(!prompt.toLowerCase(Locale.ROOT).contains("фрагмент"),
                "в промпте без контекста упомянуты фрагменты");
    }

    private static void truncatesOnlyFragmentText() {
        RagPromptBuilder builder = new RagPromptBuilder(900);
        String longText = "НАЧАЛО " + "а".repeat(5000) + " ХВОСТ";
        String prompt = builder.withContext(List.of(
                new ScoredChunk("c1", "structural", "data/a.md", "A.md", "Раздел",
                        longText, 0.5)));

        require(prompt.length() <= builder.maxContextChars(),
                "промпт длиннее лимита: " + prompt.length());
        require(prompt.contains("…"), "нет многоточия при обрезке");
        require(prompt.contains("data/a.md"), "потерян источник");
        require(prompt.contains("НАЧАЛО"), "потеряно начало текста");
        require(!prompt.contains("ХВОСТ"), "текст не обрезан");
        require(prompt.startsWith(builder.withContext(List.of())),
                "системная инструкция обрезана");
        require(prompt.contains(RagPromptBuilder.NO_ANSWER),
                "потеряна фраза об отсутствии ответа");
    }

    private static void defaultLimitTruncates() {
        RagPromptBuilder builder = new RagPromptBuilder();
        String prompt = builder.withContext(List.of(
                new ScoredChunk("c1", "structural", "data/a.md", "A.md", "Раздел",
                        "а".repeat(7000), 0.5)));
        require(prompt.length() <= RagPromptBuilder.DEFAULT_MAX_CONTEXT_CHARS,
                "промпт длиннее лимита по умолчанию: " + prompt.length());
        require(prompt.length() <= 6000, "лимит по умолчанию не 6000: " + prompt.length());
        require(prompt.contains("…"), "нет многоточия при обрезке по умолчанию");
        require(prompt.contains(RagPromptBuilder.NO_ANSWER), "потеряна инструкция");
    }

    private static void emptyChunksKeepInstruction() {
        RagPromptBuilder builder = new RagPromptBuilder();
        String empty = builder.withContext(List.of());
        require(empty.equals(builder.withContext(null)), "null и пустой список различаются");
        require(empty.contains(RagPromptBuilder.NO_ANSWER), "нет инструкции");
        require(!empty.contains("Фрагменты:"), "пустой заголовок фрагментов");
    }

    private static void deterministic() {
        RagPromptBuilder builder = new RagPromptBuilder();
        List<ScoredChunk> chunks = List.of(
                new ScoredChunk("c1", "structural", "data/a.md", "A.md", "Раздел",
                        "Текст.", 0.123456));
        require(builder.withContext(chunks).equals(builder.withContext(chunks)),
                "промпт с контекстом не детерминирован");
        require(builder.withoutContext().equals(builder.withoutContext()),
                "промпт без контекста не детерминирован");
    }

    private static void rejectsTooSmallLimit() {
        try {
            new RagPromptBuilder(10);
            throw new AssertionError("ожидалась ошибка слишком маленького лимита");
        } catch (IllegalArgumentException e) {
            require(e.getMessage().contains("Лимит"), "сообщение: " + e.getMessage());
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
