create table scenario_executions (
    id uuid primary key,
    request_key varchar(128) not null unique,
    scenario_type varchar(40) not null,
    seed bigint not null,
    run_id bigint not null unique references reconciliation_runs(id) on delete cascade,
    requested_by varchar(64) not null,
    created_at timestamp with time zone not null,
    updated_at timestamp with time zone not null
);

create table investigation_cases (
    id uuid primary key,
    source_result_id bigint not null unique references reconciliation_results(id) on delete cascade,
    scenario_id uuid references scenario_executions(id) on delete set null,
    fingerprint varchar(64) not null unique,
    title varchar(160) not null,
    severity varchar(10) not null,
    evidence text not null,
    created_by varchar(64) not null,
    created_at timestamp with time zone not null,
    updated_at timestamp with time zone not null
);
create index idx_cases_list on investigation_cases(created_at, id);

create table investigation_notes (
    id uuid primary key,
    case_id uuid not null references investigation_cases(id) on delete cascade,
    body varchar(2000) not null,
    actor varchar(64) not null,
    created_at timestamp with time zone not null,
    updated_at timestamp with time zone not null
);
create index idx_notes_case on investigation_notes(case_id, created_at, id);
