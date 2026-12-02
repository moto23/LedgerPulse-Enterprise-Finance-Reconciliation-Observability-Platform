package com.portfolio.billingreconciliation.security;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.portfolio.billingreconciliation.artifacts.PolicyRetrieval;
import com.portfolio.billingreconciliation.artifacts.InvestigationReport;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.billingreconciliation.events.InvestigationActivity;
import com.portfolio.billingreconciliation.investigation.EvidencePacket;
import com.portfolio.billingreconciliation.investigation.EvidencePacket.*;
import com.portfolio.billingreconciliation.investigation.InvestigationResponse;
import com.portfolio.billingreconciliation.investigation.InvestigationValidator;
import com.portfolio.billingreconciliation.service.*;
import com.portfolio.billingreconciliation.workspace.WorkspaceContext;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class InvestigationTools {
    private static final int LIMIT = 32;
    private final InvestigationCaseService cases;
    private final CaseEvidenceProjection projection;
    private final ScenarioService scenarios;
    private final ResolutionSimulator simulator;
    private final ResolutionService resolutions;
    private final InvestigationActivity activity;
    private final ObjectMapper json;
    private final PolicyRetrieval policies;
    private final TransactionTemplate reads;
    private final boolean training;

    InvestigationTools(InvestigationCaseService cases, CaseEvidenceProjection projection, ScenarioService scenarios,
            ResolutionSimulator simulator, ResolutionService resolutions, InvestigationActivity activity, ObjectMapper json,
            PolicyRetrieval policies, PlatformTransactionManager transactions,
            @Value("${app.security.private-training:false}") boolean training) {
        this.cases = cases;
        this.projection = projection;
        this.scenarios = scenarios;
        this.simulator = simulator;
        this.resolutions = resolutions;
        this.activity = activity;
        this.json = json;
        this.policies = policies;
        this.training = training;
        reads = new TransactionTemplate(transactions);
        reads.setReadOnly(true);
        reads.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        reads.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public Versioned getCaseEvidence(UUID caseId) { return scoped(() -> packet(caseId)); }

    public List<Observation> getTransactionHistory(UUID caseId) {
        return read(() -> observations(projection.graph(caseId)).stream()
                .filter(row -> !row.type().equals("EXCEPTION")).toList());
    }

    public List<TimelineEvent> getEventTimeline(UUID caseId) {
        return read(() -> timeline(projection.timeline(caseId, 0, LIMIT), ids(observations(projection.graph(caseId)))));
    }

    public List<String> getAvailableResolutionActions(UUID caseId) {
        return read(() -> actions(simulator.simulate(caseId)));
    }

    public ResolutionContext simulateResolution(UUID caseId) {
        return read(() -> resolution(cases.get(caseId), simulator.simulate(caseId)));
    }

    public InvestigationValidator.Validation validate(UUID caseId, String packetVersion, InvestigationResponse response) {
        return scoped(() -> {
            var current = packet(caseId);
            if (!current.packetVersion().equals(packetVersion)) {
                return new InvestigationValidator.Validation(false, List.of("PACKET_VERSION_MISMATCH"), 0);
            }
            return InvestigationValidator.validate(current.packet(), response);
        });
    }

    public PolicyRetrieval.Selection searchResolutionPolicy(UUID caseId) {
        return scoped(() -> policies.retrieve(read(() -> cases.get(caseId).type())));
    }

    public InvestigationReport report(UUID caseId, UUID resolutionId) {
        return read(() -> {
            var source = cases.evidenceSnapshot(caseId);
            var correction = resolutions.get(resolutionId);
            if (!caseId.equals(correction.caseId()) || correction.status() != ResolutionService.Status.EXECUTED
                    || !resolutionId.equals(cases.get(caseId).verifiedResolutionId())) {
                throw new ResourceNotFoundException("No verified correction for this case.");
            }
            var evidence = correction.proposal().evidenceIds();
            var audit = correction.history().stream().map(event ->
                    new InvestigationReport.Decision(event.status(), event.actor(), event.at())).toList();
            return new InvestigationReport(1, WorkspaceContext.schema(), caseId, resolutionId,
                    source.runId(), source.sourceResultId(), source.classification(), source.mismatchAmount(),
                    evidence.stream().limit(100).toList(), evidence.size() > 100, correction.proposal().action(),
                    correction.proposal().version(), correction.proposal().after(), audit);
        });
    }

    private <T> T read(Supplier<T> operation) {
        return scoped(() -> reads.execute(status -> operation.get()));
    }

    private <T> T scoped(Supplier<T> operation) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated() || authentication.getAuthorities().stream()
                .noneMatch(role -> Set.of("ROLE_ANALYST", "ROLE_MANAGER").contains(role.getAuthority()))) {
            throw new AccessDeniedException("Investigation requires an authenticated workspace member.");
        }
        String schema = training ? WorkspaceContext.TRAINING : WorkspaceContext.LEGACY;
        if (authentication.getPrincipal() instanceof DemoPrincipal demo) {
            if (!demo.expiresAt().isAfter(OffsetDateTime.now())) throw new AccessDeniedException("Workspace session expired.");
            schema = demo.schema();
        }
        try (var scope = WorkspaceContext.open(schema)) {
            return operation.get();
        }
    }

    private Versioned packet(UUID caseId) {
        var base = reads.execute(status -> ledgerPacket(caseId));
        var policy = policies.retrieve(base.investigation().classification());
        var limitations = new ArrayList<>(base.limitations());
        if (policy.unavailable() > 0) limitations.add("Some relevant policy passages were unavailable or failed integrity checks.");
        if (policy.passages().isEmpty()) limitations.add("No policy evidence could be retrieved.");
        var packet = new EvidencePacket(2, base.investigation(), base.observations(), base.relationships(), base.timeline(),
                base.historicalReplayState(), base.recordedActivity(), base.resolution(),
                policy.passages().stream().map(PolicyRetrieval.Passage::citation).toList(), policy.passages(), List.copyOf(limitations));
        try {
            byte[] content = json.writeValueAsBytes(List.of(WorkspaceContext.schema(), packet));
            return new Versioned(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content)), packet);
        } catch (NoSuchAlgorithmException | JsonProcessingException ex) {
            throw new IllegalStateException("Cannot version investigation evidence.", ex);
        }
    }

    private EvidencePacket ledgerPacket(UUID caseId) {
        var item = cases.get(caseId);
        var source = cases.evidenceSnapshot(caseId);
        var graph = projection.graph(caseId);
        var replay = projection.timeline(caseId, 0, LIMIT);
        var observations = observations(graph);
        var visible = ids(observations);
        var events = timeline(replay, visible);
        var edges = graph.edges().stream().filter(edge -> !edge.type().equals("EXCEPTION_EVIDENCE")
                && visible.contains(edge.source()) && visible.contains(edge.target())).toList();
        var history = replay.items().stream().filter(event -> event.stateAfter() != null)
                .reduce((first, last) -> last).map(CaseEvidenceProjection.Event::stateAfter).orElse(List.of());
        var projected = activity.list(caseId, 0, 9);
        var resolution = resolution(item, simulator.simulate(caseId));
        var limitations = new ArrayList<String>();
        limitations.add("Ledger observations come from the case snapshot. Replay totals describe the timed prefix included here.");
        if (source.references().isEmpty()) limitations.add("No transaction observations were captured.");
        if (source.references().size() >= LIMIT || replay.totalElements() > LIMIT || graph.coverage().auditTruncated()
                || projected.size() > 8) limitations.add("Packet limits omit additional observations, events or activity.");
        if (graph.coverage().unreplayableEvidence() > 0) limitations.add("Incomplete observations are excluded from replay totals.");
        if (resolution.currentStateCheckedBySimulator() == null) limitations.add("Current financial amounts could not be verified by the simulator.");
        if (item.verifiedResolutionId() != null && projected.isEmpty()) limitations.add("Correction activity may lag the verified resolution.");

        var identity = new CaseIdentity(caseId, source.runId(), source.sourceResultId(), source.scenarioId(),
                source.scenarioId() == null ? null : scenarios.get(source.scenarioId()).scenario(),
                source.classification(), item.status(), source.mismatchAmount(), source.currency(), source.expectedSettlementDate());
        return new EvidencePacket(2, identity, observations, edges, events, history, projected.stream().limit(8).toList(),
                resolution, List.of(), List.of(), List.copyOf(limitations));
    }

    private static List<Observation> observations(CaseEvidenceProjection.Graph graph) {
        return graph.nodes().stream().filter(node -> !node.type().equals("EVENT")).limit(LIMIT)
                .map(node -> new Observation(node.id(), node.type(), node.label(), node.amount(), node.currency(),
                        node.status(), node.timestamp())).toList();
    }

    private static Set<String> ids(List<Observation> observations) {
        return observations.stream().map(Observation::id).collect(Collectors.toSet());
    }

    private static List<TimelineEvent> timeline(CaseEvidenceProjection.Timeline replay, Set<String> visible) {
        return replay.items().stream().map(event -> new TimelineEvent(event.id(), event.type(), event.timestamp(),
                event.provenance(), event.evidenceIds().stream().filter(visible::contains).toList())).toList();
    }

    private ResolutionContext resolution(InvestigationCaseService.CaseView item, ResolutionSimulator.Proposal proposal) {
        var verified = item.verifiedResolutionId() == null ? null : resolutions.get(item.verifiedResolutionId()).proposal().after();
        return new ResolutionContext(actions(proposal), proposal.validation(), proposal.version(), proposal.before(),
                proposal.after(), item.verifiedResolutionId(), verified);
    }

    private static List<String> actions(ResolutionSimulator.Proposal proposal) {
        return proposal.supported() ? List.of(proposal.action()) : List.of();
    }
}
