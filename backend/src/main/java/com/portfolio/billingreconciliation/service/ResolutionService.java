package com.portfolio.billingreconciliation.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.billingreconciliation.domain.AppLockEntity;
import com.portfolio.billingreconciliation.domain.InvestigationCaseEntity;
import com.portfolio.billingreconciliation.repository.*;
import com.portfolio.billingreconciliation.events.CorrectionOutbox;
import com.portfolio.billingreconciliation.events.OutboxRepository;
import com.portfolio.billingreconciliation.service.ResolutionSimulator.Proposal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class ResolutionService {
    public enum Status { SUBMITTED, APPROVED, REJECTED, CANCELLED, EXECUTED }
    public record Event(Status status, String actor, String reason, OffsetDateTime at) {}
    public record Summary(UUID id, Status status, String requester, OffsetDateTime createdAt) {}
    public record Request(UUID id, UUID caseId, Status status, String requester, Proposal proposal, List<Event> history) {}

    private final JdbcTemplate db;
    private final AppLockRepository locks;
    private final InvestigationCaseRepository cases;
    private final ReconciliationResultRepository results;
    private final ResolutionSimulator simulator;
    private final DashboardService dashboard;
    private final AuditService audit;
    private final ObjectMapper json;
    private final OutboxRepository outbox;

    ResolutionService(JdbcTemplate db, AppLockRepository locks, InvestigationCaseRepository cases,
            ReconciliationResultRepository results, ResolutionSimulator simulator, DashboardService dashboard,
            AuditService audit, ObjectMapper json, OutboxRepository outbox) {
        this.db = db;
        this.locks = locks;
        this.cases = cases;
        this.results = results;
        this.simulator = simulator;
        this.dashboard = dashboard;
        this.audit = audit;
        this.json = json;
        this.outbox = outbox;
    }

    public Request submit(UUID caseId, String version, String requestKey) {
        if (version == null || !version.matches("[0-9a-f]{64}") || requestKey == null
                || requestKey.isBlank() || requestKey.length() > 128) {
            throw new IllegalArgumentException("A simulation version and a 1–128 character Idempotency-Key are required.");
        }
        lockLedger();
        var item = lockCase(caseId);
        var prior = db.queryForList("select id from resolution_requests where request_key=?", UUID.class, requestKey);
        if (!prior.isEmpty()) {
            var existing = get(prior.getFirst());
            if (!caseId.equals(existing.caseId()) || !version.equals(existing.proposal().version())
                    || !existing.requester().equals(OperatorContext.actor())) {
                throw new ConflictException("The submission key belongs to a different request.");
            }
            return existing;
        }
        Proposal proposal = current(item, version);
        UUID id = UUID.randomUUID();
        db.update("""
                insert into resolution_requests(id, case_id, request_key, version, proposal, requested_by, status, created_at)
                values(?,?,?,?,?,?,'SUBMITTED',?)
                """, id, caseId, requestKey, version, encode(proposal), OperatorContext.actor(), OffsetDateTime.now());
        event(id, Status.SUBMITTED, "Submitted for independent review.");
        return get(id);
    }

    public Request decide(UUID id, Status decision, String reason) {
        if (decision != Status.CANCELLED) requireManager();
        if (reason == null || reason.isBlank() || reason.strip().length() > 500) {
            throw new IllegalArgumentException("Provide a decision reason of 1–500 characters.");
        }
        lockLedger();
        var request = get(id);
        if (decision == Status.CANCELLED) {
            if (!request.requester().equals(OperatorContext.actor())) throw new AccessDeniedException("Only the requester can cancel.");
            if (request.status() != Status.SUBMITTED && request.status() != Status.APPROVED) throw wrongState();
        } else {
            if (decision != Status.APPROVED && decision != Status.REJECTED) throw wrongState();
            if (request.requester().equals(OperatorContext.actor())) throw new AccessDeniedException("Independent review is required.");
            if (request.status() != Status.SUBMITTED) throw wrongState();
            if (decision == Status.APPROVED) current(lockCase(request.caseId()), request.proposal().version());
        }
        transition(id, decision, reason.strip());
        return get(id);
    }

    public Request execute(UUID id) {
        requireManager();
        // Same order as the scenario worker. Ordinary reconciliations also hold the execution lock.
        locks.lockByName(AppLockService.RECONCILIATION_EXECUTION).orElseThrow();
        var ledger = lockLedger();
        var request = get(id);
        if (request.status() == Status.EXECUTED) return request;
        if (request.status() != Status.APPROVED) throw wrongState();
        var item = lockCase(request.caseId());
        var approved = request.proposal();
        var proposal = current(item, approved.version());
        if (!approved.equals(proposal)) throw new ConflictException("Approved proposal has changed.");
        for (var posting : proposal.postings()) {
            db.update("""
                    insert into resolution_reversals(request_id, kind, source_row, amount, currency)
                    values(?,?,?,?,?)
                    """, id, posting.kind(), posting.sourceRow(), posting.amount(), posting.currency());
        }
        if (!proposal.after().equals(simulator.persistedState(item))) {
            throw new ConflictException("Persisted reconciliation did not match the approved financial state.");
        }
        ledger.advanceLedgerRevision();
        dashboard.recordVerifiedCorrection(item.getSource(), id);
        item.markVerified(id);
        outbox.saveAndFlush(new CorrectionOutbox(id, item.getId(), proposal.action()));
        transition(id, Status.EXECUTED, "Persisted effective ledger reconciled to MATCHED.");
        return get(id);
    }

    private Proposal current(InvestigationCaseEntity item, String version) {
        var proposal = simulator.evaluate(item);
        if (!proposal.supported() || !version.equals(proposal.version())) {
            throw new ConflictException("Unsupported or stale proposal. Simulate again. " + proposal.validation());
        }
        return proposal;
    }

    private AppLockEntity lockLedger() {
        return locks.lockByName(AppLockService.LEDGER_PROMOTION).orElseThrow();
    }

    private InvestigationCaseEntity lockCase(UUID id) {
        var item = cases.lockById(id).orElseThrow(() -> new ResourceNotFoundException("Unknown case."));
        results.lockById(item.getSource().getId()).orElseThrow();
        return item;
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Request get(UUID id) {
        var rows = db.query("select case_id,status,requested_by,proposal from resolution_requests where id=?",
                (rs, n) -> new Request(id, rs.getObject(1, UUID.class), Status.valueOf(rs.getString(2)),
                        rs.getString(3), decode(rs.getString(4)), List.of()), id);
        if (rows.isEmpty()) throw new ResourceNotFoundException("Unknown resolution request.");
        var r = rows.getFirst();
        var history = db.query("select status, actor, reason, occurred_at from resolution_events where request_id=? order by id",
                (rs, n) -> new Event(Status.valueOf(rs.getString(1)), rs.getString(2), rs.getString(3),
                        rs.getObject(4, OffsetDateTime.class)), id);
        return new Request(id, r.caseId(), r.status(), r.requester(), r.proposal(), history);
    }

    @Transactional(readOnly = true)
    public List<Summary> list(UUID caseId, int page, int size) {
        if (!cases.existsById(caseId)) throw new ResourceNotFoundException("Unknown case.");
        if (page < 0 || size < 1 || size > 100) throw new IllegalArgumentException("Invalid page or size.");
        return db.query("""
                select id,status,requested_by,created_at from resolution_requests where case_id=?
                order by created_at desc, id limit ? offset ?
                """, (rs,n) -> new Summary(rs.getObject(1, UUID.class), Status.valueOf(rs.getString(2)),
                        rs.getString(3), rs.getObject(4, OffsetDateTime.class)), caseId, size, (long)page * size);
    }

    private void transition(UUID id, Status status, String reason) {
        db.update("update resolution_requests set status=? where id=?", status.name(), id);
        event(id, status, reason);
    }

    private void event(UUID id, Status status, String reason) {
        db.update("insert into resolution_events(request_id,status,actor,reason,occurred_at) values(?,?,?,?,?)",
                id, status.name(), OperatorContext.actor(), reason, OffsetDateTime.now());
        audit.record("RESOLUTION_" + status, "RESOLUTION_REQUEST", id.toString(), reason);
    }

    private static ConflictException wrongState() {
        return new ConflictException("The current resolution status does not permit this transition.");
    }

    private static void requireManager() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getAuthorities().stream().noneMatch(a -> "ROLE_MANAGER".equals(a.getAuthority()))) {
            throw new AccessDeniedException("Manager access is required.");
        }
    }

    private String encode(Proposal proposal) {
        try { return json.writeValueAsString(proposal); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Cannot store proposal.", e); }
    }

    private Proposal decode(String stored) {
        try { return json.readValue(stored, Proposal.class); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Cannot read proposal.", e); }
    }
}
