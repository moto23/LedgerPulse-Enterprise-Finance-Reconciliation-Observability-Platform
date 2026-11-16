alter table reconciliation_runs add column business_date date;
alter table reconciliation_runs add column provider varchar(64);
alter table reconciliation_runs add column scope_currency varchar(3);
alter table reconciliation_runs add column cutoff_timezone varchar(64);
alter table reconciliation_runs add column settlement_grace_days integer not null default 0;
alter table reconciliation_runs add column refund_tolerance_amount numeric(18, 2) not null default 0;
alter table reconciliation_runs add column progress_percent integer not null default 0;
alter table reconciliation_runs add column cancel_requested boolean not null default false;
alter table reconciliation_runs add column error_message varchar(1000);

create table app_locks (
    lock_name varchar(128) primary key,
    owner varchar(128) not null,
    created_at timestamp with time zone not null,
    updated_at timestamp with time zone not null
);

create table exception_workflow_events (
    id bigserial primary key,
    result_id bigint not null references reconciliation_results(id) on delete cascade,
    from_status varchar(32),
    to_status varchar(32) not null,
    assignee_before varchar(128),
    assignee_after varchar(128),
    note varchar(1000),
    resolution_reason varchar(1000),
    actor varchar(128) not null,
    created_at timestamp with time zone not null
);

create index idx_workflow_events_result_id on exception_workflow_events(result_id);
create index idx_runs_scope_business_date_provider on reconciliation_runs(business_date, provider);
