package ru.pyshkov.huginn.web;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.pyshkov.huginn.agent.model.ModelSwitchGuard;
import ru.pyshkov.huginn.agent.model.ModelSwitchService;
import ru.pyshkov.huginn.core.Mode;
import ru.pyshkov.huginn.core.ModelDescriptor;
import ru.pyshkov.huginn.core.ModelPort;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Панель моделей: доступные модели, активная модель и её параметры.
 * Ошибка Ollama не роняет запрос: состояние возвращается с полем {@code error},
 * чтобы интерфейс показал причину.
 */
@RestController
@RequestMapping("/api")
public class ModelController {

    /** Модель облачного режима: один элемент в списке доступных. */
    private static final String CLOUD_MODEL = "deepseek-chat";

    private final ModelPort model;
    private final ModelSwitchService models;
    private final GenerationTracker tracker;
    private final String configuredProvider;
    private final ModelSwitchGuard guard = new ModelSwitchGuard();

    public ModelController(ModelPort model, ModelSwitchService models,
                           GenerationTracker tracker,
                           @Value("${huginn.provider:ollama}") String configuredProvider) {
        this.model = model;
        this.models = models;
        this.tracker = tracker;
        this.configuredProvider = configuredProvider;
    }

    /** Активная модель, доступные модели и режим провайдера. */
    @GetMapping("/models")
    public Map<String, Object> list() {
        Map<String, Object> result = new LinkedHashMap<>();
        Mode mode;
        String provider;
        try {
            ModelDescriptor descriptor = model.descriptor();
            mode = descriptor.mode();
            provider = descriptor.provider();
            result.put("mode", mode.name());
            result.put("provider", provider == null || provider.isBlank()
                    ? providerName(mode) : provider);
            if (mode == Mode.API) {
                result.put("active", cloudActive(descriptor));
                result.put("available", List.of(cloudAvailable(descriptor)));
            } else {
                local(result, descriptor);
            }
        } catch (RuntimeException e) {
            // Делегат не инициализирован или Ollama недоступна: отдаём 200,
            // чтобы UI показал состояние, а не упал.
            Mode fallback = fallbackMode();
            result.put("mode", fallback.name());
            result.put("provider", providerName(fallback));
            result.put("active", emptyActive());
            result.put("available", List.of());
            result.put("error", message(e));
        }
        return result;
    }

    /**
     * Переключение локальной модели. Пока модель отвечает, переключение
     * запрещено; в облачном режиме модель не переключается.
     */
    @PostMapping("/models/active")
    public ResponseEntity<Map<String, Object>> activate(
            @RequestBody(required = false) SwitchRequest request) {
        // Занятость проверяем до обращений к провайдеру: ответ 409 не должен
        // зависеть от доступности Ollama. Остальные правила — в предохранителе.
        boolean busy = tracker.busy();
        Mode mode = null;
        if (!busy) {
            try {
                mode = model.descriptor().mode();
            } catch (RuntimeException e) {
                ModelSwitchGuard.Decision failure = ModelSwitchGuard.fromFailure(e);
                return error(HttpStatus.valueOf(failure.status()), failure.error());
            }
        }
        String target = request == null ? null : request.model();
        List<String> available = List.of();
        if (!busy && mode != Mode.API) {
            List<ModelSwitchService.LocalModel> local;
            try {
                local = models.listLocalModels();
            } catch (RuntimeException e) {
                ModelSwitchGuard.Decision failure = ModelSwitchGuard.fromFailure(e);
                return error(HttpStatus.valueOf(failure.status()), failure.error());
            }
            available = chatModels(local).stream()
                    .map(ModelSwitchService.LocalModel::name)
                    .toList();
        }
        ModelSwitchGuard.Decision decision =
                guard.check(busy, mode == null ? null : mode.name(), target, available);
        if (!decision.allowed()) {
            return error(HttpStatus.valueOf(decision.status()), decision.error());
        }
        try {
            models.switchTo(target, request.numCtx(), request.keepAlive());
        } catch (RuntimeException e) {
            // Ошибка переключения: 400 — некорректный запрос, 503 — модель недоступна.
            ModelSwitchGuard.Decision failure = ModelSwitchGuard.fromFailure(e);
            return error(HttpStatus.valueOf(failure.status()), failure.error());
        }
        return ResponseEntity.ok(list());
    }

    /** Локальный режим: модели из /api/tags, загрузка из /api/ps. */
    private void local(Map<String, Object> result, ModelDescriptor descriptor) {
        List<ModelSwitchService.LocalModel> local;
        try {
            local = models.listLocalModels();
        } catch (RuntimeException e) {
            // Ollama недоступна: параметры модели отдаём, состояние — нет.
            result.put("active", localActive(descriptor, List.of()));
            result.put("available", List.of());
            result.put("error", message(e));
            return;
        }
        List<ModelSwitchService.LocalModel> sorted = new ArrayList<>(local);
        sorted.sort(Comparator.comparingLong(ModelSwitchService.LocalModel::sizeBytes)
                .thenComparing(ModelSwitchService.LocalModel::name));
        result.put("active", localActive(descriptor, sorted));
        result.put("available", available(chatModels(sorted)));
    }

    /**
     * Только чат-модели: эмбеддинги ({@code embed}, {@code bge}) нельзя
     * выбирать в чате. Сортировка списка при этом сохраняется.
     */
    private static List<ModelSwitchService.LocalModel> chatModels(
            List<ModelSwitchService.LocalModel> local) {
        List<ModelSwitchService.LocalModel> chat = new ArrayList<>(local.size());
        for (ModelSwitchService.LocalModel item : local) {
            String name = item.name() == null
                    ? "" : item.name().toLowerCase(Locale.ROOT);
            if (!name.contains("embed") && !name.contains("bge")) {
                chat.add(item);
            }
        }
        return chat;
    }

    /** Активная локальная модель: параметры сервиса и состояние загрузки. */
    private Map<String, Object> localActive(ModelDescriptor descriptor,
                                            List<ModelSwitchService.LocalModel> local) {
        String current = models.currentModel();
        String id = current == null || current.isBlank() ? descriptor.id() : current;
        ModelSwitchService.LocalModel running = local.stream()
                .filter(item -> item.name().equals(id))
                .findFirst()
                .orElse(null);
        Map<String, Object> active = new LinkedHashMap<>();
        active.put("id", id);
        active.put("label", id.equals(descriptor.id())
                && descriptor.label() != null && !descriptor.label().isBlank()
                ? descriptor.label() : id);
        active.put("numCtx", models.currentNumCtx());
        active.put("keepAlive", models.currentKeepAlive());
        active.put("loaded", running != null && running.loaded());
        active.put("ramBytes", running == null ? 0L : running.vramBytes());
        active.put("sizeBytes", running == null ? 0L : running.sizeBytes());
        return active;
    }

    private static List<Map<String, Object>> available(
            List<ModelSwitchService.LocalModel> local) {
        List<Map<String, Object>> available = new ArrayList<>(local.size());
        for (ModelSwitchService.LocalModel item : local) {
            Map<String, Object> model = new LinkedHashMap<>();
            model.put("id", item.name());
            model.put("label", item.name());
            model.put("sizeBytes", item.sizeBytes());
            model.put("loaded", item.loaded());
            model.put("source", "local");
            available.add(model);
        }
        return available;
    }

    private Map<String, Object> cloudActive(ModelDescriptor descriptor) {
        String id = descriptor.id() == null || descriptor.id().isBlank()
                ? CLOUD_MODEL : descriptor.id();
        String label = descriptor.label() == null || descriptor.label().isBlank()
                ? id : descriptor.label();
        Map<String, Object> active = new LinkedHashMap<>();
        active.put("id", id);
        active.put("label", label);
        active.put("numCtx", models.currentNumCtx());
        active.put("keepAlive", models.currentKeepAlive());
        active.put("loaded", true);
        active.put("ramBytes", 0L);
        active.put("sizeBytes", 0L);
        return active;
    }

    private static Map<String, Object> cloudAvailable(ModelDescriptor descriptor) {
        String id = descriptor.id() == null || descriptor.id().isBlank()
                ? CLOUD_MODEL : descriptor.id();
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("id", id);
        model.put("label", descriptor.label() == null || descriptor.label().isBlank()
                ? id : descriptor.label());
        model.put("sizeBytes", 0L);
        model.put("loaded", true);
        model.put("source", "cloud");
        return model;
    }

    private static Map<String, Object> emptyActive() {
        Map<String, Object> active = new LinkedHashMap<>();
        active.put("id", null);
        active.put("label", null);
        active.put("numCtx", 0);
        active.put("keepAlive", null);
        active.put("loaded", false);
        active.put("ramBytes", 0L);
        active.put("sizeBytes", 0L);
        return active;
    }

    private Mode fallbackMode() {
        return "deepseek".equalsIgnoreCase(configuredProvider) ? Mode.API : Mode.LOCAL;
    }

    private static String providerName(Mode mode) {
        return mode == Mode.API ? "deepseek" : "ollama";
    }

    private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("error", message));
    }

    private static String message(RuntimeException e) {
        String text = e.getMessage();
        return text == null || text.isBlank() ? e.getClass().getSimpleName() : text;
    }

    /**
     * Тело переключения модели.
     *
     * @param model     имя локальной модели
     * @param numCtx    новое окно контекста; {@code null} — значение по умолчанию
     * @param keepAlive время удержания в памяти; {@code null} — из настроек
     */
    public record SwitchRequest(String model, Integer numCtx, String keepAlive) {
    }
}
