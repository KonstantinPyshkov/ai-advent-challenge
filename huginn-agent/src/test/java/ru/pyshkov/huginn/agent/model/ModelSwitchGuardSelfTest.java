package ru.pyshkov.huginn.agent.model;

import java.util.List;

/**
 * Самотест предохранителя переключения моделей: статусы 409/400/200,
 * текст отказа при занятости и приоритет проверок, а также маппинг ошибок
 * переключения (400 для некорректного запроса, 503 для недоступности).
 */
public final class ModelSwitchGuardSelfTest {

    private static final List<String> AVAILABLE =
            List.of("qwen3.5:2b-mlx", "qwen3.5:9b-mlx", "qwen3.5:35b-a3b");

    public static void main(String[] args) {
        ModelSwitchGuard guard = new ModelSwitchGuard();

        // Занято: 409 и просьба дождаться ответа.
        ModelSwitchGuard.Decision busy =
                guard.check(true, "LOCAL", "qwen3.5:2b-mlx", AVAILABLE);
        require(busy.status() == 409, "занято: статус " + busy.status());
        require(!busy.allowed(), "занято не должно разрешать переключение");
        require(busy.error() != null && busy.error().contains("дождитесь"),
                "занято: текст про ожидание, а не " + busy.error());

        // Облачный режим: локальную модель не переключаем.
        ModelSwitchGuard.Decision api =
                guard.check(false, "API", "qwen3.5:2b-mlx", AVAILABLE);
        require(api.status() == 400, "API: статус " + api.status());
        require(!api.allowed(), "API не должно разрешать переключение");
        require(api.error() != null && !api.error().isBlank(),
                "API: пустой текст ошибки");

        // Неизвестная модель, в том числе эмбеддинг, которого нет в списке.
        for (String unknown : List.of("nomic-embed-text:latest", "bge-m3:latest", "")) {
            ModelSwitchGuard.Decision decision =
                    guard.check(false, "LOCAL", unknown, AVAILABLE);
            require(decision.status() == 400,
                    "неизвестная модель " + unknown + ": статус " + decision.status());
            require(!decision.allowed(),
                    "неизвестная модель " + unknown + " не должна разрешать переключение");
            require(decision.error() != null && decision.error().contains("неизвестная"),
                    "неизвестная модель " + unknown + ": текст " + decision.error());
        }

        // Корректная модель из списка: 200 без ошибки.
        ModelSwitchGuard.Decision allowed =
                guard.check(false, "LOCAL", "qwen3.5:9b-mlx", AVAILABLE);
        require(allowed.status() == 200, "разрешённая модель: статус " + allowed.status());
        require(allowed.allowed(), "allowed() для корректной модели");
        require(allowed.error() == null, "разрешённая модель: ошибка " + allowed.error());

        // Приоритет: занятость важнее облачного режима.
        ModelSwitchGuard.Decision priority =
                guard.check(true, "API", "bge-m3:latest", AVAILABLE);
        require(priority.status() == 409,
                "приоритет занятости: статус " + priority.status());
        require(priority.error() != null && priority.error().contains("дождитесь"),
                "приоритет занятости: текст про ожидание, а не " + priority.error());

        // Ошибка переключения: недоступность модели — 503 с её текстом.
        ModelSwitchGuard.Decision unavailable =
                ModelSwitchGuard.fromFailure(new IllegalStateException("Ollama недоступна"));
        require(unavailable.status() == 503, "недоступна: статус " + unavailable.status());
        require(!unavailable.allowed(), "недоступность не должна разрешать переключение");
        require("Ollama недоступна".equals(unavailable.error()),
                "недоступна: текст " + unavailable.error());

        // Обычный RuntimeException с текстом — тот же 503 и тот же текст.
        ModelSwitchGuard.Decision runtimeFailure =
                ModelSwitchGuard.fromFailure(new RuntimeException("Ollama недоступна"));
        require(runtimeFailure.status() == 503,
                "RuntimeException: статус " + runtimeFailure.status());
        require("Ollama недоступна".equals(runtimeFailure.error()),
                "RuntimeException: текст " + runtimeFailure.error());

        // Ошибка провайдера (ModelException) — тоже 503, а не 500.
        ModelSwitchGuard.Decision modelFailure =
                ModelSwitchGuard.fromFailure(new ModelException("не удалось загрузить модель"));
        require(modelFailure.status() == 503,
                "ModelException: статус " + modelFailure.status());
        require("не удалось загрузить модель".equals(modelFailure.error()),
                "ModelException: текст " + modelFailure.error());

        // Некорректный запрос — 400 с исходным текстом.
        ModelSwitchGuard.Decision badRequest = ModelSwitchGuard.fromFailure(
                new IllegalArgumentException("неизвестная модель: x"));
        require(badRequest.status() == 400, "некорректный запрос: статус " + badRequest.status());
        require(!badRequest.allowed(), "некорректный запрос не должен разрешать переключение");
        require("неизвестная модель: x".equals(badRequest.error()),
                "некорректный запрос: текст " + badRequest.error());

        // Без текста: 503 с понятной причиной вместо пустой ошибки.
        ModelSwitchGuard.Decision noText = ModelSwitchGuard.fromFailure(new RuntimeException());
        require(noText.status() == 503, "без текста: статус " + noText.status());
        require(noText.error() != null && !noText.error().isBlank(),
                "без текста: пустой текст ошибки");
        require(!noText.allowed(), "без текста не должно разрешать переключение");

        System.out.println("ModelSwitchGuardSelfTest OK");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
