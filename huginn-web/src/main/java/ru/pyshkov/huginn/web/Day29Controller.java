package ru.pyshkov.huginn.web;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * API режима «Оптимизация локальной LLM» (День 29).
 *
 * <p>{@code /api/day29/status} — готовность и прогресс; {@code start} —
 * запуск прогона в существующей сессии основного чата; {@code stop} —
 * остановка с partial-отчётом. Ошибки состояния дают 409, остальные — 400.</p>
 */
@RestController
@RequestMapping("/api/day29")
public class Day29Controller {

    private final Day29Service service;

    public Day29Controller(Day29Service service) {
        if (service == null) {
            throw new IllegalArgumentException("Сервис Дня 29 обязателен");
        }
        this.service = service;
    }

    /** Готовность, сценарий и прогресс прогона. */
    @GetMapping("/status")
    public Day29Service.Status status() {
        return service.status();
    }

    /** Запускает прогон в указанной сессии. */
    @PostMapping("/start")
    public ResponseEntity<?> start(@RequestBody(required = false) StartRequest request) {
        if (request == null || request.sessionId() == null
                || request.sessionId().isBlank()) {
            return error(HttpStatus.BAD_REQUEST, "sessionId обязателен");
        }
        try {
            return ResponseEntity.ok(service.start(request.sessionId()));
        } catch (Day29Exception e) {
            return error(e.conflict() ? HttpStatus.CONFLICT : HttpStatus.BAD_REQUEST,
                    e.getMessage());
        } catch (RuntimeException e) {
            return error(HttpStatus.INTERNAL_SERVER_ERROR, message(e));
        }
    }

    /** Останавливает активный прогон. */
    @PostMapping("/stop")
    public ResponseEntity<?> stop() {
        try {
            return ResponseEntity.ok(service.stop());
        } catch (Day29Exception e) {
            return error(e.conflict() ? HttpStatus.CONFLICT : HttpStatus.BAD_REQUEST,
                    e.getMessage());
        } catch (RuntimeException e) {
            return error(HttpStatus.INTERNAL_SERVER_ERROR, message(e));
        }
    }

    private static ResponseEntity<Map<String, Object>> error(HttpStatus status,
                                                             String message) {
        return ResponseEntity.status(status).body(Map.of("error",
                message == null || message.isBlank() ? status.getReasonPhrase() : message));
    }

    private static String message(RuntimeException e) {
        String text = e.getMessage();
        return text == null || text.isBlank() ? e.getClass().getSimpleName() : text;
    }

    /**
     * Тело запуска.
     *
     * @param sessionId сессия основного чата
     */
    public record StartRequest(String sessionId) {
    }
}
