package ru.pyshkov.huginn.web;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.pyshkov.huginn.agent.rag.control.RagControlException;

import java.util.Map;

/**
 * API контрольного прогона Дня 28.
 *
 * <p>Отдельный stateless-контур: статус, start, ask по одному запросу и finish.
 * Ошибки возвращаются как {@code {"error":"..."}} с кодом 400/409/500; секреты
 * и внутренние stack trace не раскрываются.</p>
 */
@RestController
@RequestMapping("/api/rag/control")
public class RagControlController {

    private final RagControlService service;

    public RagControlController(RagControlService service) {
        this.service = service;
    }

    /** Статус контрольного контура. */
    @GetMapping("/status")
    public ResponseEntity<?> status() {
        try {
            return ResponseEntity.ok(service.status());
        } catch (RuntimeException e) {
            return ResponseEntity.status(500).body(error(message(e)));
        }
    }

    /** Начинает прогон и возвращает runId, роль и списки вопросов/ловушек. */
    @PostMapping("/start")
    public ResponseEntity<?> start() {
        try {
            return ResponseEntity.ok(service.start());
        } catch (RagControlException e) {
            return ResponseEntity.status(500).body(error(e.getMessage()));
        } catch (RuntimeException e) {
            return ResponseEntity.status(500).body(error(message(e)));
        }
    }

    /** Выполняет один вопрос или ловушку. */
    @PostMapping("/ask")
    public ResponseEntity<?> ask(@RequestBody(required = false) AskRequest request) {
        if (request == null) {
            return ResponseEntity.badRequest().body(error("Тело запроса обязательно"));
        }
        try {
            return ResponseEntity.ok(service.ask(request.runId(), request.questionId(),
                    request.phase()));
        } catch (RagControlException e) {
            return ResponseEntity.status(e.conflict() ? 409 : 400)
                    .body(error(e.getMessage()));
        } catch (RuntimeException e) {
            return ResponseEntity.status(500).body(error(message(e)));
        }
    }

    /** Завершает прогон и сохраняет отчёт роли. */
    @PostMapping("/finish")
    public ResponseEntity<?> finish(@RequestBody(required = false) FinishRequest request) {
        if (request == null) {
            return ResponseEntity.badRequest().body(error("Тело запроса обязательно"));
        }
        try {
            return ResponseEntity.ok(service.finish(request.runId()));
        } catch (RagControlException e) {
            return ResponseEntity.status(e.conflict() ? 409 : 400)
                    .body(error(e.getMessage()));
        } catch (RuntimeException e) {
            return ResponseEntity.status(500).body(error(message(e)));
        }
    }

    private static Map<String, String> error(String message) {
        return Map.of("error", message == null || message.isBlank()
                ? "Неизвестная ошибка контрольного прогона" : message);
    }

    private static String message(RuntimeException e) {
        String text = e.getMessage();
        return text == null || text.isBlank() ? e.getClass().getSimpleName() : text;
    }

    /** Тело {@code POST /ask}. */
    public record AskRequest(String runId, String questionId, String phase) {
    }

    /** Тело {@code POST /finish}. */
    public record FinishRequest(String runId) {
    }
}
