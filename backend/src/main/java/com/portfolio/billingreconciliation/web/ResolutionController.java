package com.portfolio.billingreconciliation.web;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.portfolio.billingreconciliation.service.ResolutionDiscrepancy;
import com.portfolio.billingreconciliation.service.ResolutionService;
import com.portfolio.billingreconciliation.service.ResolutionSimulator;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class ResolutionController {
    private final ResolutionSimulator simulator;
    private final ResolutionService resolutions;

    ResolutionController(ResolutionSimulator simulator, ResolutionService resolutions) {
        this.simulator = simulator;
        this.resolutions = resolutions;
    }

    record Submission(String version) {}
    record Decision(String reason) {}
    record Available(List<String> actions, String validation) {}
    record ProposalView(@JsonUnwrapped ResolutionSimulator.Proposal proposal, ResolutionDiscrepancy discrepancy) {
        ProposalView(ResolutionSimulator.Proposal proposal) {
            this(proposal, ResolutionDiscrepancy.from(proposal));
        }
    }
    record RequestView(UUID id, UUID caseId, ResolutionService.Status status, String requester,
            ProposalView proposal, List<ResolutionService.Event> history) {
        RequestView(ResolutionService.Request request) {
            this(request.id(), request.caseId(), request.status(), request.requester(), new ProposalView(request.proposal()), request.history());
        }
    }

    @GetMapping("/cases/{id}/resolution-actions")
    Available actions(@PathVariable UUID id) {
        var proposal = simulator.simulate(id);
        return new Available(proposal.supported() ? List.of(proposal.action()) : List.of(), proposal.validation());
    }

    @PostMapping("/cases/{id}/resolution-simulation")
    ProposalView simulate(@PathVariable UUID id) { return new ProposalView(simulator.simulate(id)); }

    @PostMapping("/cases/{id}/resolutions")
    @ResponseStatus(HttpStatus.CREATED)
    RequestView submit(@PathVariable UUID id, @RequestBody Submission body,
            @RequestHeader(value="Idempotency-Key", required=false) String key) {
        return new RequestView(resolutions.submit(id, body.version(), key));
    }

    @GetMapping("/cases/{id}/resolutions")
    List<ResolutionService.Summary> list(@PathVariable UUID id, @RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="20") int size) {
        return resolutions.list(id, page, size);
    }

    @GetMapping("/resolutions/{id}")
    RequestView get(@PathVariable UUID id) { return new RequestView(resolutions.get(id)); }

    @PostMapping("/resolutions/{id}/approve")
    RequestView approve(@PathVariable UUID id, @RequestBody Decision body) {
        return new RequestView(resolutions.decide(id, ResolutionService.Status.APPROVED, body.reason()));
    }

    @PostMapping("/resolutions/{id}/reject")
    RequestView reject(@PathVariable UUID id, @RequestBody Decision body) {
        return new RequestView(resolutions.decide(id, ResolutionService.Status.REJECTED, body.reason()));
    }

    @PostMapping("/resolutions/{id}/cancel")
    RequestView cancel(@PathVariable UUID id, @RequestBody Decision body) {
        return new RequestView(resolutions.decide(id, ResolutionService.Status.CANCELLED, body.reason()));
    }

    @PostMapping("/resolutions/{id}/execute")
    RequestView execute(@PathVariable UUID id) { return new RequestView(resolutions.execute(id)); }
}
