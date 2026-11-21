package ru.pyshkov.huginn.agent.store;

import ru.pyshkov.huginn.core.TaskState;
import ru.pyshkov.huginn.core.TaskStore;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public final class InMemoryTaskStore implements TaskStore {

    private final Map<String, TaskState> states = new ConcurrentHashMap<>();

    @Override
    public Optional<TaskState> find(String sessionId) {
        return Optional.ofNullable(states.get(sessionId));
    }

    @Override
    public TaskState save(TaskState state) {
        states.put(state.sessionId(), state);
        return state;
    }

    @Override
    public List<TaskState> list() {
        return new ArrayList<>(states.values());
    }

    @Override
    public void delete(String sessionId) {
        states.remove(sessionId);
    }
}
