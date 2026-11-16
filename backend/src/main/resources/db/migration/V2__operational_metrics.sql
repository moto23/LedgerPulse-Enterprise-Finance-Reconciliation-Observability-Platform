alter table import_jobs add column error_count integer not null default 0;
alter table import_jobs add column duration_ms bigint;

create table import_errors (
    id bigserial primary key,
    job_id bigint not null references import_jobs(id) on delete cascade,
    row_number bigint not null,
    column_name varchar(128),
    error_message varchar(1000) not null,
    raw_record varchar(2000),
    created_at timestamp with time zone not null,
    updated_at timestamp with time zone not null
);

create index idx_import_errors_job_id on import_errors(job_id);

alter table reconciliation_runs add column matched_count integer not null default 0;
alter table reconciliation_runs add column result_count integer not null default 0;
alter table reconciliation_runs add column duration_ms bigint;
