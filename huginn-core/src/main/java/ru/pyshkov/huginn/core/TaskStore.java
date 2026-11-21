package ru.pyshkov.huginn.core;

import java.util.List;
import java.util.Optional;

public interface TaskStore {

    Optional<TaskState> find(String sessionId);

    TaskState save(TaskState state);

    List<TaskState> list();

    void delete(String sessionId);
}
