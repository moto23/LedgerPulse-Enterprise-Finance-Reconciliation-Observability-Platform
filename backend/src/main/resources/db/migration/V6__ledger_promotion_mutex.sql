-- A permanent row gives every import the same transaction-scoped write lock.
insert into app_locks (lock_name, owner, created_at, updated_at)
select 'ledger-promotion', 'database', current_timestamp, current_timestamp
where not exists (select 1 from app_locks where lock_name = 'ledger-promotion');

-- Failed attempts retain their key and history without claiming the key on retry.
alter table import_jobs add column failure_attempt bigint not null default 0;
update import_jobs set failure_attempt = id where status = 'FAILED';
drop index uq_import_jobs_type_idempotency_status;
create unique index uq_import_jobs_type_key_status_attempt
    on import_jobs(import_type, idempotency_key, status, failure_attempt);
