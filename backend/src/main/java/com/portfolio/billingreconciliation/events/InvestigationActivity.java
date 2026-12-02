package com.portfolio.billingreconciliation.events;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.billingreconciliation.repository.InvestigationCaseRepository;
import com.portfolio.billingreconciliation.service.ResourceNotFoundException;
import com.portfolio.billingreconciliation.workspace.WorkspaceContext;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class InvestigationActivity {
    public record Entry(UUID eventId, UUID resolutionId, String action, OffsetDateTime occurredAt) {}
    static class InvalidEvent extends RuntimeException {
        InvalidEvent() { super("Invalid correction event or inactive workspace"); }
    }

    private final ObjectMapper json;
    private final JdbcTemplate db;
    private final OutboxRepository outbox;
    private final InvestigationCaseRepository cases;
    private final TransactionTemplate tx;
    private final EventMetrics metrics;

    InvestigationActivity(ObjectMapper json, JdbcTemplate db, OutboxRepository outbox, InvestigationCaseRepository cases,
            PlatformTransactionManager manager, EventMetrics metrics) {
        this.json = json;
        this.db = db;
        this.outbox = outbox;
        this.cases = cases;
        this.tx = new TransactionTemplate(manager);
        this.tx.setPropagationBehavior(TransactionTemplate.PROPAGATION_REQUIRES_NEW);
        this.metrics = metrics;
    }

    public void consume(String key, String value) {
        try {
            CorrectionEvent incoming = parse(key, value);
            // Bind the schema before acquiring the transactional connection.
            try (var scope = WorkspaceContext.open(incoming.workspace())) {
                boolean applied = Boolean.TRUE.equals(tx.execute(status -> project(incoming)));
                (applied ? metrics.processed : metrics.duplicates).increment();
            }
        } catch (RuntimeException e) {
            metrics.consumerFailures.increment();
            throw e;
        }
    }

    private CorrectionEvent parse(String key, String value) {
        if (value == null || value.length() > 4096) throw new InvalidEvent();
        try {
            var event = json.readValue(value, CorrectionEvent.class);
            if (event == null || event.schemaVersion() != 1 || !CorrectionEvent.TYPE.equals(event.eventType())
                    || event.eventId() == null || event.workspace() == null || event.workspace().length() > 40
                    || !event.key().equals(key)) throw new InvalidEvent();
            return event;
        } catch (JsonProcessingException ex) { throw new InvalidEvent(); }
    }

    private boolean project(CorrectionEvent event) {
        int active = db.queryForObject("""
                select count(*) from public.workspace_catalog where schema_name=? and schema_name=current_schema
                and (expires_at is null or expires_at > current_timestamp)
                """, Integer.class, event.workspace());
        if (active != 1) throw new InvalidEvent();
        // A matching committed source authenticates the full envelope. This lock also serializes concurrent replays.
        var source = outbox.lockEvent(event.eventId()).orElseThrow(InvalidEvent::new);
        if (!source.event().equals(event)) throw new InvalidEvent();
        if (db.queryForObject("select count(*) from investigation_activity where event_id=?", Integer.class, event.eventId()) != 0) {
            return false;
        }
        db.update("""
                insert into investigation_activity(event_id, case_id, resolution_id, action, occurred_at)
                select event_id, correlation_id, aggregate_id, action, occurred_at from correction_outbox where event_id=?
                """, event.eventId());
        return true;
    }

    public List<Entry> list(UUID caseId, int page, int size) {
        if (!cases.existsById(caseId)) throw new ResourceNotFoundException("Unknown case.");
        if (page < 0 || size < 1 || size > 100) throw new IllegalArgumentException("Invalid page or size.");
        return db.query("""
                select event_id, resolution_id, action, occurred_at from investigation_activity
                where case_id=? order by occurred_at desc,event_id limit ? offset ?
                """, (rs,n) -> new Entry(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getObject(4, OffsetDateTime.class)), caseId, size, (long) page * size);
    }
}
