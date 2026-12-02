package com.portfolio.billingreconciliation.web;

import com.portfolio.billingreconciliation.domain.ReconciliationStatus;
import com.portfolio.billingreconciliation.domain.ScenarioType;
import com.portfolio.billingreconciliation.service.ScenarioService;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/scenarios")
public class ScenarioController {
    private final ScenarioService scenarios;

    public ScenarioController(ScenarioService scenarios) {
        this.scenarios = scenarios;
    }

    @GetMapping
    public List<Definition> list() {
        return Arrays.stream(ScenarioType.values()).map(type ->
                new Definition(type, type.description(), type.expectedStatus())).toList();
    }

    @PostMapping("/executions")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ScenarioService.Execution start(@RequestHeader(value = "Idempotency-Key", required = false) String key, @RequestBody Start input) {
        if (input.seed() == null) {
            throw new IllegalArgumentException("Specify a scenario seed.");
        }
        return scenarios.start(input.scenario(), input.seed(), key);
    }

    @GetMapping("/executions/{id}")
    public ScenarioService.Execution get(@PathVariable UUID id) {
        return scenarios.get(id);
    }

    public record Start(ScenarioType scenario, Long seed) {}
    public record Definition(ScenarioType scenario, String description, ReconciliationStatus expectedStatus) {}
}
