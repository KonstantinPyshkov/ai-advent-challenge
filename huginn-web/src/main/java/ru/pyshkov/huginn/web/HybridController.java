package ru.pyshkov.huginn.web;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * API гибридного режима Дня 30.
 *
 * <p>{@code /api/day30/status} — готовность, прогресс, счётчики и последний
 * маршрут; {@code start} — запуск прогона в существующей сессии основного чата;
 * {@code stop} — идемпотентная остановка; {@code offline} — переключение
 * имитации офлайна. Ошибки состояния дают 409, остальные — 400/500, тело
 * ошибки — {@code {code, message}}.</p>
 */
@RestController
@RequestMapping("/api/day30")
public class HybridController {

    private final HybridService service;

    public HybridController(HybridService service) {
        if (service == null) {
            throw new IllegalArgumentException("Сервис Дня 30 обязателен");
        }
        this.service = service;
    }

    /** Готовность, прогресс и счётчики прогона. */
    @GetMapping("/status")
    public HybridService.Status status() {
        return service.status();
    }

    /** Запускает прогон в указанной сессии. */
    @PostMapping("/start")
    public ResponseEntity<?> start(@RequestBody(required = false) StartRequest request) {
        if (request == null || request.sessionId() == null
                || request.sessionId().isBlank()) {
            return error(HttpStatus.BAD_REQUEST,
                    HybridService.HybridException.CODE_FAILED, "sessionId обязателен");
        }
        try {
            return ResponseEntity.ok(service.start(request.sessionId()));
        } catch (HybridService.HybridException e) {
            return error(e.conflict() ? HttpStatus.CONFLICT : HttpStatus.BAD_REQUEST,
                    e.code(), e.getMessage());
        } catch (RuntimeException e) {
            return error(HttpStatus.INTERNAL_SERVER_ERROR,
                    HybridService.HybridException.CODE_FAILED, message(e));
        }
    }

    /** Останавливает прогон; без активного прогона ответ тот же. */
    @PostMapping("/stop")
    public ResponseEntity<?> stop() {
        try {
            return ResponseEntity.ok(service.stop());
        } catch (RuntimeException e) {
            return error(HttpStatus.INTERNAL_SERVER_ERROR,
                    HybridService.HybridException.CODE_FAILED, message(e));
        }
    }

    /** Переключает офлайн-проверку. */
    @PostMapping("/offline")
    public ResponseEntity<?> offline(@RequestBody(required = false) OfflineRequest request) {
        if (request == null || request.enabled() == null) {
            return error(HttpStatus.BAD_REQUEST,
                    HybridService.HybridException.CODE_FAILED, "enabled обязателен");
        }
        try {
            return ResponseEntity.ok(service.setOffline(request.enabled()));
        } catch (RuntimeException e) {
            return error(HttpStatus.INTERNAL_SERVER_ERROR,
                    HybridService.HybridException.CODE_FAILED, message(e));
        }
    }

    private static ResponseEntity<Map<String, Object>> error(HttpStatus status,
                                                             String code,
                                                             String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code == null || code.isBlank()
                ? HybridService.HybridException.CODE_FAILED : code);
        body.put("message", message == null || message.isBlank()
                ? status.getReasonPhrase() : message);
        return ResponseEntity.status(status).body(body);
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

    /**
     * Тело переключателя офлайна.
     *
     * @param enabled {@code true} — облако считается недоступным
     */
    public record OfflineRequest(Boolean enabled) {
    }
}
