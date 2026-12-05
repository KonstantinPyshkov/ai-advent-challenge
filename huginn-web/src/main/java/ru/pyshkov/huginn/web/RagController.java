package ru.pyshkov.huginn.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import ru.pyshkov.huginn.agent.rag.RagEvalConfig;
import ru.pyshkov.huginn.agent.rag.RagEvalLoader;
import ru.pyshkov.huginn.agent.rag.RagEvaluation;
import ru.pyshkov.huginn.core.ModelPort;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * RAG API: статус готовности и прогон 10 контрольных вопросов.
 *
 * <p>Прогон выполняется в общем executor приложения и отдаёт прогресс через
 * SSE. Одновременно разрешён только один прогон: второй запрос получает
 * событие {@code eval_error} с текстом «Прогон уже идёт».</p>
 */
@RestController
@RequestMapping("/api/rag")
public class RagController {

    private static final long EVAL_TIMEOUT_MS = 900_000L;

    private final RagRuntime runtime;
    private final ModelPort model;
    private final ExecutorService executor;
    private final ObjectMapper json;
    private final AtomicBoolean running = new AtomicBoolean(false);

    public RagController(RagRuntime runtime, ModelPort model,
                         ExecutorService executor, ObjectMapper json) {
        this.runtime = runtime;
        this.model = model;
        this.executor = executor;
        this.json = json;
    }

    /** Статус RAG: Qdrant, Ollama, индекс, вопросы проверки. */
    @GetMapping("/status")
    public RagStatusService.Status status() {
        return runtime.status();
    }

    /** Последний сохранённый отчёт или 404 с понятной ошибкой. */
    @GetMapping("/eval/latest")
    public ResponseEntity<?> latest() {
        RagConfig config = runtime.config();
        if (!config.configured()) {
            return ResponseEntity.status(404).body(error(config.problem()));
        }
        Path path = Path.of(config.evalResults());
        if (!Files.isRegularFile(path)) {
            return ResponseEntity.status(404).body(error(
                    "Отчёт RAG-проверки не найден: " + config.evalResults()));
        }
        try {
            return ResponseEntity.ok(RagEvaluation.load(path));
        } catch (RuntimeException e) {
            return ResponseEntity.status(500).body(error(message(e)));
        }
    }

    /** Запускает прогон 10 вопросов и стримит прогресс. */
    @PostMapping(value = "/eval/run", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter run() {
        SseEmitter emitter = new SseEmitter(EVAL_TIMEOUT_MS);
        if (!running.compareAndSet(false, true)) {
            executor.submit(() -> {
                emitQuietly(emitter, "eval_error", Map.of("message", "Прогон уже идёт"));
                emitter.complete();
            });
            return emitter;
        }
        executor.submit(() -> {
            try {
                runEvaluation(emitter);
                emitter.complete();
            } catch (RuntimeException e) {
                emitQuietly(emitter, "eval_error", Map.of("message", message(e)));
                emitter.complete();
            } finally {
                running.set(false);
            }
        });
        return emitter;
    }

    private void runEvaluation(SseEmitter emitter) {
        RagConfig config = runtime.config();
        if (!config.configured()) {
            throw new IllegalStateException(config.problem());
        }
        if (!config.enabled()) {
            throw new IllegalStateException("RAG выключен в config/rag.json");
        }
        RagEvaluation evaluation = runtime.evaluation();
        if (evaluation == null) {
            throw new IllegalStateException("RAG-проверка недоступна: нет индекса "
                    + config.indexDb());
        }

        RagEvalConfig questions = new RagEvalLoader().load(Path.of(config.evalQuestions()));

        Map<String, Object> started = new LinkedHashMap<>();
        started.put("total", questions.questions().size());
        started.put("model", modelId());
        started.put("strategy", config.strategy());
        started.put("topK", config.topK());
        emit(emitter, "eval_started", started);

        RagEvaluation.Report report = evaluation.run(questions.questions(), progress -> {
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("index", progress.index());
            event.put("total", progress.total());
            event.put("phase", progress.phase());
            event.put("questionId", progress.questionId());
            emit(emitter, "eval_progress", event);
        });
        emit(emitter, "eval_done", report);
    }

    private String modelId() {
        try {
            String id = model.descriptor().id();
            return id == null || id.isBlank() ? "unknown" : id;
        } catch (RuntimeException e) {
            return "unknown";
        }
    }

    private void emit(SseEmitter emitter, String name, Object payload) {
        try {
            emitter.send(SseEmitter.event().name(name).data(json.writeValueAsString(payload)));
        } catch (IOException e) {
            throw new RuntimeException("SSE client disconnected", e);
        }
    }

    private void emitQuietly(SseEmitter emitter, String name, Object payload) {
        try {
            emit(emitter, name, payload);
        } catch (RuntimeException ignored) {
            // Клиент уже отключился: завершение потока важнее доставки ошибки.
        }
    }

    private static Map<String, Object> error(String message) {
        return Map.of("error", message == null ? "Неизвестная ошибка RAG" : message);
    }

    private static String message(RuntimeException e) {
        String text = e.getMessage();
        return text == null || text.isBlank() ? e.getClass().getSimpleName() : text;
    }
}
