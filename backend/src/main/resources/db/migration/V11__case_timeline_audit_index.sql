create index idx_audit_entity_time on audit_logs (entity_type, entity_id, created_at, id);
