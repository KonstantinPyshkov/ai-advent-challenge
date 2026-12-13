package ru.pyshkov.huginn.agent.model;

import ru.pyshkov.huginn.core.AgentEvent;
import ru.pyshkov.huginn.core.ChatCommand;
import ru.pyshkov.huginn.core.ChatResult;
import ru.pyshkov.huginn.core.ModelDescriptor;
import ru.pyshkov.huginn.core.ModelPort;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Порт, который можно переключить на другую модель без пересоздания
 * Spring-контекста: держит актуальный делегат в {@link AtomicReference}.
 */
public final class DelegatingModelPort implements ModelPort {

    private final AtomicReference<ModelPort> delegate = new AtomicReference<>();

    public DelegatingModelPort() {
    }

    public DelegatingModelPort(ModelPort initial) {
        delegate.set(initial);
    }

    public void set(ModelPort port) {
        delegate.set(port);
    }

    /** Сбрасывает делегата: последующие вызовы сообщат, что модель не инициализирована. */
    public void clear() {
        delegate.set(null);
    }

    /** Текущий делегат или null, если модель ещё не выбрана. */
    public ModelPort current() {
        return delegate.get();
    }

    @Override
    public ModelDescriptor descriptor() {
        return require().descriptor();
    }

    @Override
    public ChatResult chat(ChatCommand command) {
        return require().chat(command);
    }

    @Override
    public ChatResult chat(ChatCommand command, Consumer<AgentEvent> events) {
        return require().chat(command, events);
    }

    private ModelPort require() {
        ModelPort port = delegate.get();
        if (port == null) {
            throw new IllegalStateException("модель не инициализирована");
        }
        return port;
    }
}
