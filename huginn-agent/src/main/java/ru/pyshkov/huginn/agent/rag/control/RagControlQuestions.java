package ru.pyshkov.huginn.agent.rag.control;

import java.util.List;

/**
 * Набор контрольного прогона: ровно 10 вопросов и 5 ловушек.
 *
 * @param questions вопросы в порядке прогона
 * @param traps     ловушки в порядке прогона
 */
public record RagControlQuestions(List<RagControlQuestion> questions,
                                  List<RagControlTrap> traps) {

    public RagControlQuestions {
        questions = questions == null ? List.of() : List.copyOf(questions);
        traps = traps == null ? List.of() : List.copyOf(traps);
    }
}
