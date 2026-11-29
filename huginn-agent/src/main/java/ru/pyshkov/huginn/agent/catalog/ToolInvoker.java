package ru.pyshkov.huginn.agent.catalog;

import ru.pyshkov.huginn.core.ToolContext;
import ru.pyshkov.huginn.core.ToolResult;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Исполняет инструмент с таймаутом. Ошибка и таймаут возвращаются как
 * результат, а не исключение: модель должна узнать о сбое.
 */
public final class ToolInvoker {

    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public ToolResult invoke(ToolBinding binding, JsonNode arguments, ToolContext context,
                             Duration timeout) {
        String name = binding.name();
        Future<ToolResult> future = executor.submit(
                () -> binding.tool().execute(arguments, context));
        try {
            long millis = Math.max(1, timeout == null ? 10_000 : timeout.toMillis());
            return future.get(millis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            return new ToolResult(null, name,
                    "Ошибка: таймаут инструмента " + describe(timeout), true);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            return new ToolResult(null, name,
                    "Ошибка инструмента: " + message(cause), true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new ToolResult(null, name, "Ошибка: вызов инструмента прерван", true);
        }
    }

    private static String describe(Duration timeout) {
        return timeout == null ? "10 с" : timeout.toSeconds() + " с";
    }

    private static String message(Throwable error) {
        String text = error.getMessage();
        return text == null || text.isBlank() ? error.getClass().getSimpleName() : text;
    }
}
