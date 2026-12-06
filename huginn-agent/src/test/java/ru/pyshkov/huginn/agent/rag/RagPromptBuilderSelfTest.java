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
        restoredQuestionOverload();
        restoredQuestionRespectsLimit();
        taskMemoryWithoutFragments();
        taskMemoryWithoutFragmentsAndWithoutMemory();
        taskMemoryWithFragments();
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

    private static void restoredQuestionOverload() {
        RagPromptBuilder builder = new RagPromptBuilder();
        List<ScoredChunk> chunks = List.of(
                new ScoredChunk("c1", "structural", "data/a.md", "A.md", "Раздел",
                        "Текст ответа.", 0.5));
        String prompt = builder.withCitations(chunks, "Как настроить Ollama?");
        require(prompt.startsWith(RagPromptBuilder.RESTORED_QUESTION_PREFIX
                        + "Как настроить Ollama?"),
                "нет строки восстановленного вопроса: " + prompt.substring(0, 120));
        require(prompt.contains("Текст ответа."), "потеряны фрагменты");
        require(prompt.contains("[1]"), "потеряна нумерация фрагментов");
        require(prompt.contains("Вводная часть сообщения"),
                "нет правила про вводную часть в диалоге: " + prompt);
        require(prompt.contains("ответь той частью, которая подтверждена"),
                "нет правила про частичный ответ: " + prompt);

        String single = builder.withCitations(chunks);
        require(!single.contains(RagPromptBuilder.RESTORED_QUESTION_PREFIX),
                "строка восстановления появилась без вопроса");
        require(!single.contains("Вводная часть сообщения"),
                "правило диалога попало в путь Дней 22–24");
        require(builder.withCitations(chunks, null).equals(single),
                "null-вопрос изменил промпт");
        require(builder.withCitations(chunks, " ").equals(single),
                "пустой вопрос изменил промпт");
        String noFragments = builder.withCitations(List.of(), "Как настроить Ollama?");
        require(noFragments.contains(RagPromptBuilder.RESTORED_QUESTION_PREFIX),
                "строка восстановления потеряна при пустых фрагментах");
        require(noFragments.contains("Вводная часть сообщения"),
                "нет правил диалога при пустых фрагментах");
    }

    private static void restoredQuestionRespectsLimit() {
        RagPromptBuilder builder = new RagPromptBuilder(2500);
        List<ScoredChunk> chunks = List.of(
                new ScoredChunk("c1", "structural", "data/a.md", "A.md", "Раздел",
                        "Короткий текст.", 0.5));
        String prompt = builder.withCitations(chunks, "а".repeat(5000));
        require(prompt.length() <= builder.maxContextChars(),
                "промпт длиннее лимита: " + prompt.length());
        require(prompt.contains("…"), "нет многоточия при обрезке вопроса");
        require(builder.withCitations(chunks, "а".repeat(5000)).equals(
                        builder.withCitations(chunks, "а".repeat(5000))),
                "промпт не детерминирован");
    }

    private static void taskMemoryWithoutFragments() {
        RagPromptBuilder builder = new RagPromptBuilder();
        String prompt = builder.withCitationsAndTaskMemory(
                List.of(), "Какова цель похода?", true);
        require(!prompt.contains(RagPromptBuilder.THRESHOLD_REFUSAL),
                "остался отказ по порогу: " + prompt);
        require(prompt.contains("Память задачи"), "нет блока памяти в правилах");
        require(prompt.contains("[M] память задачи"), "нет формата memory-источников");
        require(prompt.contains(RagPromptBuilder.CITATIONS_REFUSAL),
                "нет фразы отказа");
        require(prompt.contains(RagPromptBuilder.RESTORED_QUESTION_PREFIX
                        + "Какова цель похода?"),
                "нет строки восстановленного вопроса");
        require(prompt.contains("Фрагменты не переданы"), "нет пометки об отсутствии фрагментов");
    }

    private static void taskMemoryWithoutFragmentsAndWithoutMemory() {
        RagPromptBuilder builder = new RagPromptBuilder();
        String prompt = builder.withCitationsAndTaskMemory(
                List.of(), "Какова цель похода?", false);
        require(prompt.equals(builder.withCitations(List.of())),
                "отказ изменился без фрагментов и памяти: " + prompt);
        require(prompt.contains(RagPromptBuilder.THRESHOLD_REFUSAL),
                "нет прежнего отказа по порогу");
        require(!prompt.contains("[M] память задачи"), "появился формат памяти без памяти");
    }

    private static void taskMemoryWithFragments() {
        RagPromptBuilder builder = new RagPromptBuilder();
        String prompt = builder.withCitationsAndTaskMemory(List.of(
                        new ScoredChunk("c1", "structural", "data/a.md", "A.md", "Раздел",
                                "Текст фрагмента.", 0.5)),
                "Что уже уточнено?", true);
        require(prompt.contains("Текст фрагмента."), "потерян текст фрагмента");
        require(prompt.contains("[1]"), "потеряна нумерация фрагментов");
        require(prompt.contains("[M] память задачи · <ключ>"),
                "нет формата памяти: " + prompt);
        require(prompt.contains("Цитаты обязательны только"),
                "нет правила про цитаты только для фрагментов");
        require(prompt.contains("Вводная часть сообщения"),
                "нет правила про вводную часть: " + prompt);
        require(prompt.contains("ответь той частью, которая подтверждена"),
                "нет правила про частичный ответ: " + prompt);
        require(prompt.contains(RagPromptBuilder.RESTORED_QUESTION_PREFIX
                        + "Что уже уточнено?"),
                "нет строки восстановленного вопроса");
        require(!prompt.contains(RagPromptBuilder.THRESHOLD_REFUSAL),
                "в промпте с фрагментами остался отказ по порогу");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
