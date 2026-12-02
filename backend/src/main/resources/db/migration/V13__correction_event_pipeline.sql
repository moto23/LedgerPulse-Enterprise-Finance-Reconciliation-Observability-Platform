create table correction_outbox (
    event_id uuid primary key,
    event_type varchar(64) not null,
    schema_version integer not null,
    workspace varchar(40) not null,
    aggregate_id uuid not null references resolution_requests(id),
    correlation_id uuid not null references investigation_cases(id),
    occurred_at timestamp with time zone not null,
    action varchar(64) not null,
    status varchar(12) not null check (status in ('PENDING','PUBLISHED','FAILED')),
    failures integer default 0 not null,
    next_attempt_at timestamp with time zone not null,
    published_at timestamp with time zone,
    last_failure varchar(80),
    unique (event_type, aggregate_id)
);
create index correction_outbox_ready on correction_outbox(status, next_attempt_at, event_id);

-- The activity row doubles as the durable receipt for this projection.
create table investigation_activity (
    event_id uuid primary key references correction_outbox(event_id),
    case_id uuid not null references investigation_cases(id),
    resolution_id uuid not null references resolution_requests(id),
    action varchar(64) not null,
    occurred_at timestamp with time zone not null,
    processed_at timestamp with time zone not null default current_timestamp
);
create index activity_by_case on investigation_activity(case_id, occurred_at, event_id);

-- Invalid deliveries can have no trustworthy workspace. Keep only broker coordinates.
create table if not exists public.correction_event_quarantine (
    topic varchar(249) not null,
    partition_id integer not null,
    record_offset bigint not null,
    failed_at timestamp with time zone not null default current_timestamp,
    primary key(topic, partition_id, record_offset)
);
