package ru.pyshkov.huginn.agent.rag.bench;

import java.util.List;

/**
 * Контрольный вопрос Дня 29 без ловушек и без разрешения по индексу.
 *
 * @param id       стабильный идентификатор вопроса
 * @param question текст вопроса, который уходит в чат
 * @param facts    группы фактов: ответ верен, если в нём есть все группы
 * @param anchor   якорная фраза для справки
 * @param chunkId  chunk_id якорного фрагмента или {@code null}
 * @param category категория вопроса по источнику
 */
public record Day29Question(
        String id,
        String question,
        List<List<String>> facts,
        String anchor,
        String chunkId,
        String category
) {
    public Day29Question {
        id = id == null ? "" : id.strip();
        question = question == null ? "" : question.strip();
        anchor = anchor == null ? "" : anchor;
        chunkId = chunkId == null || chunkId.isBlank() ? null : chunkId.strip();
        category = category == null ? "" : category;
        if (facts == null) {
            facts = List.of();
        } else {
            List<List<String>> copy = new java.util.ArrayList<>(facts.size());
            for (List<String> group : facts) {
                copy.add(group == null ? List.of() : List.copyOf(group));
            }
            facts = List.copyOf(copy);
        }
    }
}
