package ru.pyshkov.huginn.agent.rag;

/**
 * Самотест шаблонов {@link TaskMemoryQuestion}: явный вопрос о памяти и
 * расширенный набор «не извлекать факты».
 */
public final class TaskMemoryQuestionSelfTest {

    public static void main(String[] args) {
        triggersAnswerPositive();
        triggersAnswerNegative();
        skipsFactsPositive();
        skipsFactsKeepsOldPhrases();
        skipsFactsNegative();
        System.out.println("TaskMemoryQuestionSelfTest OK");
    }

    private static void triggersAnswerPositive() {
        for (String message : new String[]{
                "Покажи память задачи",
                "Напомни, что мы решили",
                "Что уже уточнено?",
                "Покажи память",
                "покажи   память   задачи"}) {
            require(TaskMemoryQuestion.triggersAnswer(message),
                    "не распознан вопрос о памяти: " + message);
        }
    }

    private static void triggersAnswerNegative() {
        for (String message : new String[]{
                "Какова цель похода?",
                "Какие ограничения у похода?",
                "Что уточнили?",
                "Расскажи про память",
                "Напомнил коллеге о встрече",
                "",
                "   ",
                null}) {
            require(!TaskMemoryQuestion.triggersAnswer(message),
                    "ложный вопрос о памяти: " + message);
        }
    }

    private static void skipsFactsPositive() {
        for (String message : new String[]{
                "Покажи память задачи",
                "Напомни, что мы решили",
                "Что уже уточнено?",
                "Покажи память",
                "Какова цель похода?",
                "Какие ограничения?",
                "Что уточнили?"}) {
            require(TaskMemoryQuestion.skipsFacts(message),
                    "не пропущено извлечение фактов: " + message);
        }
    }

    private static void skipsFactsKeepsOldPhrases() {
        for (String message : new String[]{
                "Что сейчас записано в факте «срок»?",
                "Назови текущее значение",
                "Скопируй значение факта",
                "Текущее значение факта",
                "Проверь память"}) {
            require(TaskMemoryQuestion.skipsFacts(message),
                    "прежняя фраза памяти не распознана: " + message);
        }
    }

    private static void skipsFactsNegative() {
        for (String message : new String[]{
                "Расскажи про Ollama",
                "Цель похода — Дагестан",
                "Ограничения обсудим позже",
                "",
                null}) {
            require(!TaskMemoryQuestion.skipsFacts(message),
                    "ложный пропуск извлечения фактов: " + message);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
