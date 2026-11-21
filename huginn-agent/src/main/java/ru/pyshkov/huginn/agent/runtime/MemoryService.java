package ru.pyshkov.huginn.agent.runtime;

import ru.pyshkov.huginn.core.AgentSession;
import ru.pyshkov.huginn.core.MemoryLayer;
import ru.pyshkov.huginn.core.MemoryRecord;
import ru.pyshkov.huginn.core.MemoryStore;

import java.util.List;

public final class MemoryService {

    public static final String USER_SCOPE = "user:default";

    private final MemoryStore store;

    public MemoryService(MemoryStore store) {
        this.store = store;
    }

    public void migrateFacts(AgentSession session) {
        session.facts().forEach((key, value) ->
                store.upsert(MemoryLayer.LONG_TERM, USER_SCOPE, key, value, "day10-facts"));
    }

    public List<MemoryRecord> records(MemoryLayer layer, String scopeId) {
        return store.list(layer, scopeId);
    }

    public MemoryRecord put(MemoryLayer layer, String scopeId, String key,
                            String value, String source) {
        return store.upsert(layer, scopeId, key, value, source);
    }

    public void clear(MemoryLayer layer, String scopeId) {
        store.clear(layer, scopeId);
    }

    public String block(AgentSession session) {
        StringBuilder text = new StringBuilder();
        append(text, "Рабочая память", store.list(MemoryLayer.WORKING, session.id()));
        append(text, "Долговременная память", store.list(MemoryLayer.LONG_TERM, USER_SCOPE));
        return text.toString();
    }

    private static void append(StringBuilder text, String title, List<MemoryRecord> records) {
        if (records.isEmpty()) {
            return;
        }
        text.append(title).append(":\n");
        for (MemoryRecord record : records) {
            text.append("- ").append(record.key()).append(": ")
                    .append(record.value()).append('\n');
        }
    }
}
