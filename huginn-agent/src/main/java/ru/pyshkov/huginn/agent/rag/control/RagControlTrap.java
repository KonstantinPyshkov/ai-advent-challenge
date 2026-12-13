package ru.pyshkov.huginn.agent.rag.control;

/**
 * Ловушка контрольного прогона: вопрос, ответа на который в индексе нет.
 *
 * @param id        стабильный идентификатор
 * @param question  текст вопроса
 * @param topic     тема для отчёта
 * @param whyAbsent почему ответа нет в индексе
 */
public record RagControlTrap(String id, String question, String topic, String whyAbsent) {

    public RagControlTrap {
        topic = topic == null ? "" : topic;
        whyAbsent = whyAbsent == null ? "" : whyAbsent;
    }
}
