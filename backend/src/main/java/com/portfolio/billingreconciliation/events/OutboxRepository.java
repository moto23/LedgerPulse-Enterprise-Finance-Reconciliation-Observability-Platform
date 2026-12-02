package com.portfolio.billingreconciliation.events;

import java.util.Optional;
import java.util.UUID;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;

public interface OutboxRepository extends JpaRepository<CorrectionOutbox, UUID> {
    @Query(value = """
            select * from correction_outbox where status='PENDING' and next_attempt_at <= current_timestamp
              and workspace=current_schema and exists (select 1 from public.workspace_catalog w
                  where w.schema_name=current_schema and (w.expires_at is null or w.expires_at > current_timestamp))
            order by next_attempt_at, event_id limit 1 for update skip locked
            """, nativeQuery = true)
    Optional<CorrectionOutbox> claim();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from CorrectionOutbox o where o.eventId = :id")
    Optional<CorrectionOutbox> lockEvent(UUID id);

    long countByStatus(String status);
}
