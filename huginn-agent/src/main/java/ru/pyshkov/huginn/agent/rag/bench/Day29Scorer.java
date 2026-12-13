package ru.pyshkov.huginn.agent.rag.bench;

import ru.pyshkov.huginn.agent.rag.RagText;
import ru.pyshkov.huginn.agent.rag.ScoredChunk;
import ru.pyshkov.huginn.agent.rag.control.RagControlSchema;

import java.util.List;

/**
 * Оценка одного ответа Дня 29 по содержанию и строгой JSON-схеме.
 *
 * <p>Основная метрика {@link Score#correct()} — строгая, как в Дне 28:
 * валидная JSON-схема, не отказ и все группы фактов. Дополнительно считается
 * содержательная верность {@link Score#contentCorrect()}: не отказ и все
 * группы фактов в распознанном тексте, даже если JSON/цитаты невалидны.
 * Сравнение идёт через {@link RagText#contains(String, String)} — та же
 * нормализация, что в контрольном прогоне Дня 28.</p>
 */
public final class Day29Scorer {

    private final RagControlSchema schema;

    public Day29Scorer() {
        this(new RagControlSchema());
    }

    Day29Scorer(RagControlSchema schema) {
        this.schema = schema == null ? new RagControlSchema() : schema;
    }

    /**
     * Проверяет сырой ответ.
     *
     * @param raw    сырой текст модели
     * @param chunks чанки, переданные модели
     * @param facts  группы фактов вопроса
     * @return оценка без исключений
     */
    public Score score(String raw, List<ScoredChunk> chunks, List<List<String>> facts) {
        RagControlSchema.Validation validation = schema.validate(raw, chunks);
        boolean factsPresent = factsPresent(validation.answer(), facts);
        boolean correct = validation.valid() && !validation.refused() && factsPresent;
        boolean contentCorrect = !validation.refused() && factsPresent;
        return new Score(validation.valid(), validation.refused(), correct,
                contentCorrect, validation.answer(), validation.errors(),
                validation.sources(), validation.citations());
    }

    /**
     * Все группы фактов присутствуют в ответе.
     *
     * @param answer текст ответа
     * @param facts  группы альтернатив
     * @return {@code true}, если групп нет или каждая группа найдена
     */
    public static boolean factsPresent(String answer, List<List<String>> facts) {
        if (facts == null || facts.isEmpty()) {
            return false;
        }
        for (List<String> group : facts) {
            if (group == null || group.isEmpty()) {
                return false;
            }
            boolean found = false;
            for (String alternative : group) {
                if (RagText.contains(answer, alternative)) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                return false;
            }
        }
        return true;
    }

    /**
     * Итог проверки ответа.
     *
     * @param valid   JSON-схема, источники и цитаты валидны
     * @param refused модель отказалась
     * @param correct строгая верность: валиден, не отказ и содержит все факты
     * @param contentCorrect содержательная верность: не отказ и все факты,
     *                       даже при невалидной схеме
     * @param answer  текст ответа из схемы
     * @param errors  причины невалидности
     * @param sources источники, разобранные схемой
     * @param citations цитаты, разобранные схемой
     */
    public record Score(boolean valid, boolean refused, boolean correct,
                        boolean contentCorrect, String answer,
                        List<String> errors,
                        List<RagControlSchema.Source> sources,
                        List<RagControlSchema.Quote> citations) {
        public Score {
            answer = answer == null ? "" : answer;
            errors = errors == null ? List.of() : List.copyOf(errors);
            sources = sources == null ? List.of() : List.copyOf(sources);
            citations = citations == null ? List.of() : List.copyOf(citations);
        }
    }
}
