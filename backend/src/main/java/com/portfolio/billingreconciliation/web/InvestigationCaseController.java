package com.portfolio.billingreconciliation.web;

import com.portfolio.billingreconciliation.domain.InvestigationCaseEntity.Severity;
import com.portfolio.billingreconciliation.domain.OperationalStatus;
import com.portfolio.billingreconciliation.domain.ReconciliationStatus;
import com.portfolio.billingreconciliation.service.CaseEvidenceProjection;
import com.portfolio.billingreconciliation.service.InvestigationCaseService;
import com.portfolio.billingreconciliation.service.InvestigationCaseService.CaseView;
import com.portfolio.billingreconciliation.service.InvestigationCaseService.Note;
import com.portfolio.billingreconciliation.service.LedgerEvidence;
import com.portfolio.billingreconciliation.service.ScenarioService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/cases")
public class InvestigationCaseController {
    private final InvestigationCaseService cases;
    private final ScenarioService scenarios;
    private final CaseEvidenceProjection projection;

    public InvestigationCaseController(InvestigationCaseService cases, ScenarioService scenarios,
            CaseEvidenceProjection projection) {
        this.cases = cases;
        this.scenarios = scenarios;
        this.projection = projection;
    }

    @GetMapping
    public PageView<CaseView> list(@RequestParam(required = false) OperationalStatus status,
            @RequestParam(required = false) Severity severity, @RequestParam(required = false) ReconciliationStatus type,
            @RequestParam(required = false) String assignee, @RequestParam(required = false) UUID scenarioId,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        if (scenarioId != null) {
            scenarios.get(scenarioId);
        }
        return PageView.of(cases.list(status, severity, type, assignee, scenarioId,
                pagination(page, size, Sort.Direction.DESC)));
    }

    @GetMapping("/{id}")
    public CaseView get(@PathVariable UUID id) {
        return cases.get(id);
    }

    @PatchMapping("/{id}")
    public CaseView update(@PathVariable UUID id, @RequestBody InvestigationCaseService.Update update,
            HttpServletRequest caller) {
        return cases.update(id, update, caller.isUserInRole("MANAGER"));
    }

    @GetMapping("/{id}/evidence")
    public List<LedgerEvidence.Reference> evidence(@PathVariable UUID id) {
        return cases.evidence(id);
    }

    @GetMapping("/{id}/graph")
    public CaseEvidenceProjection.Graph graph(@PathVariable UUID id) {
        return projection.graph(id);
    }

    @GetMapping("/{id}/timeline")
    public CaseEvidenceProjection.Timeline timeline(@PathVariable UUID id,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return projection.timeline(id, page, size);
    }

    @GetMapping("/{id}/notes")
    public PageView<Note> notes(@PathVariable UUID id, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return PageView.of(cases.notes(id, pagination(page, size, Sort.Direction.ASC)));
    }

    @PostMapping("/{id}/notes")
    @ResponseStatus(HttpStatus.CREATED)
    public Note addNote(@PathVariable UUID id, @RequestBody NewNote note) {
        return cases.addNote(id, note.body());
    }

    private PageRequest pagination(int page, int size, Sort.Direction direction) {
        if (page < 0 || size < 1 || size > 100) {
            throw new IllegalArgumentException("Use a nonnegative page and a size of 1 to 100.");
        }
        return PageRequest.of(page, size, Sort.by(direction, "createdAt", "id"));
    }

    public record NewNote(String body) {}
    public record PageView<T>(List<T> items, int page, int size, long totalElements, int totalPages) {
        static <T> PageView<T> of(Page<T> page) {
            return new PageView<>(page.getContent(), page.getNumber(), page.getSize(),
                    page.getTotalElements(), page.getTotalPages());
        }
    }
}
