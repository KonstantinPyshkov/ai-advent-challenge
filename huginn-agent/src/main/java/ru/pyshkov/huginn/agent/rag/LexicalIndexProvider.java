package ru.pyshkov.huginn.agent.rag;

import ru.pyshkov.huginn.agent.index.DocumentIndexStore;

import java.util.HashMap;
import java.util.Map;

/**
 * Ленивый кэш лексических индексов: отдельный {@link Bm25Index} на каждую
 * стратегию нарезки.
 *
 * <p>Индексы fixed и structural никогда не смешиваются: поиск идёт только по
 * чанкам запрошенной стратегии. Создание индекса потокобезопасно и выполняется
 * один раз на стратегию.</p>
 */
public final class LexicalIndexProvider {

    private final DocumentIndexStore store;
    private final Map<String, Bm25Index> indexes = new HashMap<>();

    public LexicalIndexProvider(DocumentIndexStore store) {
        if (store == null) {
            throw new IllegalArgumentException("Хранилище локального индекса обязательно");
        }
        this.store = store;
    }

    /**
     * Возвращает индекс стратегии, читая чанки при первом обращении.
     *
     * @param strategy имя стратегии
     * @return лексический индекс
     * @throws IllegalArgumentException если стратегия не найдена в локальном индексе
     */
    public synchronized Bm25Index forStrategy(String strategy) {
        if (strategy == null || strategy.isBlank()) {
            throw new IllegalArgumentException("Имя стратегии нарезки обязательно");
        }
        Bm25Index cached = indexes.get(strategy);
        if (cached != null) {
            return cached;
        }
        if (!store.hasStrategy(strategy)) {
            throw new IllegalArgumentException("Стратегия нарезки не найдена в локальном индексе: "
                    + strategy);
        }
        Bm25Index built = Bm25Index.build(store.readChunks(strategy));
        indexes.put(strategy, built);
        return built;
    }
}
