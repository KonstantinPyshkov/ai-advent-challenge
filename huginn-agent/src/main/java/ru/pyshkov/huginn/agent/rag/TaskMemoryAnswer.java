package ru.pyshkov.huginn.agent.rag;

import ru.pyshkov.huginn.agent.runtime.MemoryService;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Детерминированный ответ из текущих значений памяти задачи.
 *
 * <p>Собирает строки в порядке {@code цель}, {@code ограничение},
 * {@code уточнено} и источники {@code origin="memory"} с уникальными
 * отрицательными индексами. Пустая память даёт пустой текст и пустой список
 * источников. Модель не вызывается.</p>
 */
public final class TaskMemoryAnswer {

    public static final String SOURCE = "память задачи";

    private static final List<Entry> ENTRIES = List.of(
            new Entry("цель", "Цель: "),
            new Entry("ограничение", "Ограничения: "),
            new Entry("уточнено", "Уточнено: "));

    private final MemoryService memory;

    public TaskMemoryAnswer(MemoryService memory) {
        if (memory == null) {
            throw new IllegalArgumentException("MemoryService обязателен");
        }
        this.memory = memory;
    }

    /**
     * Собирает текст и memory-источники из памяти сессии.
     *
     * @param sessionId идентификатор сессии
     * @return ответ из памяти; при пустой памяти — пустые текст и источники
     */
    public Answer build(String sessionId) {
        Map<String, String> current = memory.preview(sessionId).current();
        StringBuilder text = new StringBuilder();
        List<RagSource> sources = new ArrayList<>();
        int index = 0;
        for (Entry entry : ENTRIES) {
            String value = current.get(entry.key());
            if (value == null || value.isBlank()) {
                continue;
            }
            if (!text.isEmpty()) {
                text.append('\n');
            }
            text.append(entry.label()).append(value.strip());
            sources.add(new RagSource(-1 - index++, SOURCE, entry.key(), "", 0.0,
                    RagSource.ORIGIN_MEMORY));
        }
        return new Answer(text.toString(), List.copyOf(sources));
    }

    private record Entry(String key, String label) {
    }

    /**
     * Готовый ответ из памяти.
     *
     * @param text    строки «Цель:…», «Ограничения:…», «Уточнено:…» через перевод строки
     * @param sources memory-источники с уникальными отрицательными индексами
     */
    public record Answer(String text, List<RagSource> sources) {

        public Answer {
            text = text == null ? "" : text;
            sources = sources == null ? List.of() : List.copyOf(sources);
        }
    }
}
