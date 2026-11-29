package ru.pyshkov.huginn.web;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.pyshkov.huginn.agent.jobs.ScheduleException;
import ru.pyshkov.huginn.agent.jobs.ScheduleRequest;
import ru.pyshkov.huginn.agent.jobs.ScheduleRun;
import ru.pyshkov.huginn.agent.jobs.ScheduleService;
import ru.pyshkov.huginn.agent.jobs.ScheduleTask;
import ru.pyshkov.huginn.agent.jobs.ScheduleUnavailableException;
import ru.pyshkov.huginn.agent.jobs.ScheduleValidation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@RestController
@RequestMapping("/api/schedules")
public class ScheduleController {

    private final ScheduleService schedules;

    public ScheduleController(ScheduleService schedules) {
        this.schedules = schedules;
    }

    @GetMapping
    public Map<String, Object> list() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("enabled", schedules.enabled());
        Map<String, Object> defaults = new LinkedHashMap<>();
        defaults.put("pair", schedules.config().defaultPair());
        defaults.put("collectSeconds", schedules.config().defaultCollectSeconds());
        defaults.put("summarySeconds", schedules.config().defaultSummarySeconds());
        result.put("defaults", defaults);
        List<Map<String, Object>> tasks = new ArrayList<>();
        for (ScheduleTask task : schedules.list()) {
            tasks.add(view(task));
        }
        result.put("tasks", tasks);
        return result;
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(@RequestBody ScheduleRequest request) {
        try {
            ScheduleTask task = schedules.create(request);
            return ResponseEntity.status(201).body(view(task));
        } catch (ScheduleUnavailableException e) {
            return ResponseEntity.status(409).body(Map.of("error", e.getMessage()));
        } catch (ScheduleException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Map<String, Object>> delete(@PathVariable("id") String id) {
        if (schedules.find(id).isEmpty()) {
            return ResponseEntity.status(404).body(Map.of("error", "Задача не найдена"));
        }
        schedules.delete(id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}/runs")
    public ResponseEntity<List<Map<String, Object>>> runs(
            @PathVariable("id") String id,
            @RequestParam(name = "limit", defaultValue = "20") int limit) {
        if (schedules.find(id).isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (ScheduleRun run : schedules.runs(id, limit)) {
            result.add(run(run));
        }
        return ResponseEntity.ok(result);
    }

    private Map<String, Object> view(ScheduleTask task) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", task.id());
        item.put("title", task.title());
        item.put("pair", task.pair());
        item.put("pairLabel", ScheduleValidation.label(task.pair()));
        item.put("collectIntervalSeconds", task.collectIntervalSeconds());
        item.put("summaryIntervalSeconds", task.summaryIntervalSeconds());
        item.put("enabled", task.enabled());
        item.put("collectCount", task.collectCount());
        item.put("errorCount", task.errorCount());
        item.put("summaryCount", task.summaryCount());
        item.put("createdAt", task.createdAt());
        schedules.nextRunAt(task.id()).ifPresent(next -> item.put("nextRunAt", next));
        schedules.lastRun(task.id()).ifPresent(run -> item.put("lastRun", run(run)));
        Optional<ScheduleRun> lastSummary = schedules.lastSummary(task.id());
        lastSummary.ifPresent(run -> item.put("lastSummary", run(run)));
        return item;
    }

    private static Map<String, Object> run(ScheduleRun run) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", run.id());
        item.put("kind", run.kind());
        item.put("startedAt", run.startedAt());
        item.put("finishedAt", run.finishedAt());
        item.put("status", run.status());
        item.put("toolName", run.toolName());
        item.put("detailJson", run.detailJson());
        return item;
    }
}
