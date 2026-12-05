package ru.pyshkov.huginn.agent.rag;

import java.util.List;

/** Самотест промпта с обязательными источниками и дословными цитатами. */
public final class RagCitationPromptSelfTest {

    public static void main(String[] args) {
        withCitationsHasBlocksAndRules();
        emptyChunksRequireThresholdRefusal();
        deterministicAndLimited();
        oldWithContextUnchanged();
        System.out.println("RagCitationPromptSelfTest OK");
    }

    private static void withCitationsHasBlocksAndRules() {
        String prompt = new RagPromptBuilder().withCitations(List.of(
                new ScoredChunk("c1", "structural", "data/a.md", "A.md", "Глава 1",
                        "Москва основана в 1147 году.", 0.87)));

        require(prompt.contains("[1]"), "нет номера фрагмента");
        require(prompt.contains("chunk_id: c1"), "нет chunk_id в заголовке фрагмента");
        require(prompt.contains("Источники:"), "нет блока Источники");
        require(prompt.contains("Цитаты:"), "нет блока Цитаты");
        require(prompt.contains("дословн"), "нет требования дословности");
        require(prompt.contains("[N] <source> · <section> · <chunk_id>"),
                "нет формата источника");
        require(prompt.contains("[N] «дословный фрагмент»"), "нет формата цитаты");
        require(prompt.contains(RagPromptBuilder.CITATIONS_REFUSAL),
                "нет фразы отказа в промпте");
        require(prompt.contains("score: 0.8700"), "нет score фрагмента");
        require(prompt.contains("Москва основана в 1147 году."), "нет текста фрагмента");
        require(prompt.contains("не считаются нарушением краткости"),
                "блоки не исключены из ограничения краткости");
        require(prompt.contains("Обязательный чек-лист"),
                "нет обязательного чек-листа");
        require(prompt.contains("ответ → «Источники:» → «Цитаты:»"),
                "нет порядка блоков в чек-листе");
        require(prompt.contains("считается недействительным"),
                "нет запрета ответа без цитат");
        require(prompt.contains("даже если он короткий"),
                "короткий ответ без цитат не запрещён");
        require(prompt.contains("1–3 строки"), "нет требования 1–3 цитат");
        require(prompt.contains("Каждое утверждение ответа должно быть подтверждено "
                        + "хотя бы одной цитатой"),
                "нет требования подтверждения каждого утверждения");
        require(prompt.contains("не добавляй в ответ утверждений, которых нет в цитатах"),
                "нет запрета утверждений вне цитат");
        require(prompt.contains("Цитаты должны покрывать ответ"),
                "нет требования покрытия ответа цитатами");
        require(prompt.contains("не помещаются в 1–3 цитаты"),
                "нет правила сокращать ответ под 1–3 цитаты");
        require(prompt.contains("сократи ответ"), "нет требования сократить ответ");
        require(prompt.contains("не оставляй утверждения без цитат"),
                "разрешены утверждения без цитат");

        int exampleStart = prompt.indexOf("Пример структуры");
        int fragments = prompt.indexOf("\n\nФрагменты:");
        require(exampleStart >= 0, "нет примера структуры");
        String example = prompt.substring(exampleStart,
                fragments > exampleStart ? fragments : prompt.length());
        require(example.contains("Ответ: <одно-три предложения ответа>"),
                "нет блока ответа в примере");
        require(example.contains("Источники:") && example.contains("Цитаты:"),
                "в примере нет трёх блоков");
        require(example.indexOf("Ответ:") < example.indexOf("Источники:")
                        && example.indexOf("Источники:") < example.indexOf("Цитаты:"),
                "в примере нарушен порядок блоков");
        require(!example.contains("Москва"), "в примере есть содержание корпуса");
    }

    private static void emptyChunksRequireThresholdRefusal() {
        String empty = new RagPromptBuilder().withCitations(List.of());
        require(empty.equals(new RagPromptBuilder().withCitations(null)),
                "null и пустой список различаются");
        require(empty.contains(RagPromptBuilder.THRESHOLD_REFUSAL),
                "нет отказа по порогу");
        require(empty.contains("Фрагменты не переданы"), "нет пометки об отсутствии фрагментов");
        require(!empty.contains("Фрагменты:\n"), "добавлен пустой блок фрагментов");
    }

    private static void deterministicAndLimited() {
        RagPromptBuilder builder = new RagPromptBuilder();
        List<ScoredChunk> chunks = List.of(
                new ScoredChunk("c1", "structural", "data/a.md", "A.md", "Раздел",
                        "а".repeat(7000), 0.5));
        String first = builder.withCitations(chunks);
        require(first.equals(builder.withCitations(chunks)), "промпт не детерминирован");
        require(first.length() <= RagPromptBuilder.DEFAULT_MAX_CONTEXT_CHARS,
                "промпт длиннее лимита: " + first.length());
        require(first.contains("…"), "нет многоточия при обрезке");
        require(first.contains("chunk_id: c1"), "потерян заголовок фрагмента");
        require(first.contains(RagPromptBuilder.CITATIONS_REFUSAL), "потеряна инструкция");
    }

    private static void oldWithContextUnchanged() {
        RagPromptBuilder builder = new RagPromptBuilder();
        String old = builder.withContext(List.of(
                new ScoredChunk("c1", "structural", "data/a.md", "A.md", "Раздел",
                        "Текст.", 0.5)));
        require(old.contains(RagPromptBuilder.NO_ANSWER), "старый промпт потерял NO_ANSWER");
        require(!old.contains("chunk_id"), "старый промпт получил chunk_id");
        require(!old.contains("Цитаты:"), "старый промпт получил блок цитат");
        require(builder.withoutContext().contains("своим знаниям"),
                "старый промпт без контекста изменился");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
