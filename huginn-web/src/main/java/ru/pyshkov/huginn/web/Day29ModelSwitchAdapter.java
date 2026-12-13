package ru.pyshkov.huginn.web;

import ru.pyshkov.huginn.agent.model.ModelSwitchService;
import ru.pyshkov.huginn.agent.rag.bench.Day29ModelSwitch;

import java.util.List;

/**
 * Адаптер Spring-бина {@link ModelSwitchService} под узкий порт Дня 29.
 *
 * <p>Сервис прогона не знает про конкретный класс и легко подменяется в
 * самотестах; в приложении все вызовы идут в единственный
 * {@code ModelSwitchService}, который синхронизирован и выгружает чужие
 * модели.</p>
 */
public final class Day29ModelSwitchAdapter implements Day29ModelSwitch {

    private final ModelSwitchService delegate;

    public Day29ModelSwitchAdapter(ModelSwitchService delegate) {
        if (delegate == null) {
            throw new IllegalArgumentException("ModelSwitchService обязателен");
        }
        this.delegate = delegate;
    }

    @Override
    public List<ModelSwitchService.LocalModel> listLocalModels() {
        return delegate.listLocalModels();
    }

    @Override
    public List<ModelSwitchService.LocalModel> runningModels() {
        return delegate.runningModels();
    }

    @Override
    public ModelSwitchService.SwitchResult switchTo(String model, Integer numCtx,
                                                    String keepAlive) {
        return delegate.switchTo(model, numCtx, keepAlive);
    }

    @Override
    public String currentModel() {
        return delegate.currentModel();
    }

    @Override
    public int currentNumCtx() {
        return delegate.currentNumCtx();
    }

    @Override
    public String currentKeepAlive() {
        return delegate.currentKeepAlive();
    }
}
