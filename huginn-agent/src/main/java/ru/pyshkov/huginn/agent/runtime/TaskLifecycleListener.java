package ru.pyshkov.huginn.agent.runtime;

/**
 * События жизненного цикла задачи. Вызываются после сохранения состояния,
 * поэтому одинаково работают для API, кнопки и инструмента модели.
 */
public interface TaskLifecycleListener {

    void started(String sessionId);

    void completed(String sessionId);

    TaskLifecycleListener NONE = new TaskLifecycleListener() {
        @Override
        public void started(String sessionId) {
        }

        @Override
        public void completed(String sessionId) {
        }
    };
}
