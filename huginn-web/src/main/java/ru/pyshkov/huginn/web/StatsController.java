package ru.pyshkov.huginn.web;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.pyshkov.huginn.agent.runtime.TokenStatsService;
import ru.pyshkov.huginn.core.ConversationStore;
import ru.pyshkov.huginn.core.ModelPort;
import ru.pyshkov.huginn.core.TokenStats;

import java.math.BigDecimal;

@RestController
@RequestMapping("/api")
public class StatsController {

    private final ConversationStore store;
    private final ModelPort model;
    private final BigDecimal usdRub;

    public StatsController(ConversationStore store, ModelPort model,
                           @Value("${huginn.usd-rub:82.14}") BigDecimal usdRub) {
        this.store = store;
        this.model = model;
        this.usdRub = usdRub;
    }

    @GetMapping("/sessions/{id}/stats")
    public ResponseEntity<TokenStats> stats(@PathVariable("id") String id) {
        return store.find(id)
                .map(session -> ResponseEntity.ok(
                        TokenStatsService.compute(session, model.descriptor(), usdRub)))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }
}
