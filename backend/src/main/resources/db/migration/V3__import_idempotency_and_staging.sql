alter table import_jobs add column file_hash varchar(64);
alter table import_jobs add column source_batch_id varchar(128);
alter table import_jobs add column idempotency_key varchar(160);

create unique index uq_import_jobs_type_idempotency_status
    on import_jobs(import_type, idempotency_key, status);

create table import_staging_batches (
    id bigserial primary key,
    import_job_id bigint not null references import_jobs(id) on delete cascade,
    import_type varchar(32) not null,
    staging_table varchar(128) not null,
    row_count integer not null default 0,
    promoted_at timestamp with time zone,
    created_at timestamp with time zone not null,
    updated_at timestamp with time zone not null
);
