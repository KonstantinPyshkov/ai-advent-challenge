package ru.pyshkov.huginn.web;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.pyshkov.huginn.agent.runtime.InvariantService;
import ru.pyshkov.huginn.core.Invariant;
import ru.pyshkov.huginn.core.InvariantChange;
import ru.pyshkov.huginn.core.InvariantCheck;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only API политики: показать правила, перечитать файлы, отдать историю
 * и счётчик блокировок. Создавать и менять инварианты через API нельзя.
 */
@RestController
@RequestMapping("/api/invariants")
public class InvariantController {

    private final InvariantService invariants;

    public InvariantController(InvariantService invariants) {
        this.invariants = invariants;
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> view(
            @RequestParam(name = "sessionId", required = false) String sessionId) {
        try {
            InvariantService.View view = invariants.view(sessionId);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("global", scope(view.global()));
            body.put("session", scope(view.session()));
            body.put("blocked", view.blocked());
            return ResponseEntity.ok(body);
        } catch (InvariantService.InvariantException e) {
            return badRequest(e.getMessage());
        }
    }

    @PostMapping("/reload")
    public ResponseEntity<Map<String, Object>> reload(
            @RequestBody(required = false) ReloadRequest request) {
        String sessionId = request == null ? null : request.sessionId();
        try {
            InvariantService.ReloadResult result = invariants.reload(sessionId);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("global", scope(new InvariantService.ScopeView(
                    result.global().version(), result.global().invariants().size(),
                    activeCount(result.global().invariants()),
                    result.global().invariants())));
            body.put("session", scope(new InvariantService.ScopeView(
                    result.session().version(), result.session().invariants().size(),
                    activeCount(result.session().invariants()),
                    result.session().invariants())));
            body.put("changes", result.changes());
            body.put("appliedAt", result.appliedAt());
            body.put("message", result.changes().isEmpty()
                    ? "Содержимое не изменилось" : "Применены изменения: "
                      + result.changes().size());
            return ResponseEntity.ok(body);
        } catch (InvariantService.InvariantException e) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("error", e.getMessage());
            return ResponseEntity.badRequest().body(body);
        }
    }

    @GetMapping("/history")
    public ResponseEntity<Map<String, Object>> history(
            @RequestParam(name = "sessionId", required = false) String sessionId,
            @RequestParam(name = "limit", defaultValue = "50") int limit) {
        try {
            List<InvariantChange> changes = invariants.history(sessionId, clamp(limit));
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("changes", changes);
            body.put("count", changes.size());
            return ResponseEntity.ok(body);
        } catch (InvariantService.InvariantException e) {
            return badRequest(e.getMessage());
        }
    }

    @GetMapping("/checks")
    public ResponseEntity<Map<String, Object>> checks(
            @RequestParam(name = "sessionId", required = false) String sessionId,
            @RequestParam(name = "limit", defaultValue = "50") int limit) {
        try {
            List<InvariantCheck> checks = invariants.checks(sessionId, clamp(limit));
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("count", invariants.blockedCount(sessionId));
            body.put("checks", checks);
            return ResponseEntity.ok(body);
        } catch (InvariantService.InvariantException e) {
            return badRequest(e.getMessage());
        }
    }

    private static ResponseEntity<Map<String, Object>> badRequest(String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", message);
        return ResponseEntity.badRequest().body(body);
    }

    private static int clamp(int limit) {
        return Math.max(1, Math.min(500, limit));
    }

    private static int activeCount(List<Invariant> invariants) {
        int active = 0;
        for (Invariant invariant : invariants) {
            if (Boolean.TRUE.equals(invariant.active())) {
                active++;
            }
        }
        return active;
    }

    private static Map<String, Object> scope(InvariantService.ScopeView view) {
        Map<String, Object> scope = new LinkedHashMap<>();
        scope.put("version", view.version());
        scope.put("count", view.count());
        scope.put("activeCount", view.activeCount());
        List<Map<String, Object>> items = new ArrayList<>();
        for (Invariant invariant : view.invariants()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", invariant.id());
            item.put("source", invariant.source());
            item.put("title", invariant.title());
            item.put("category", invariant.category());
            item.put("rule", invariant.rule());
            item.put("enforcement", invariant.enforcement());
            item.put("terms", invariant.terms());
            item.put("maxAmount", invariant.maxAmount());
            item.put("contextTerms", invariant.contextTerms());
            item.put("active", invariant.active());
            items.add(item);
        }
        scope.put("invariants", items);
        return scope;
    }

    public record ReloadRequest(String sessionId) {
    }
}
