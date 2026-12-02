alter table app_locks add column ledger_revision bigint default 0 not null;

create table resolution_requests (
    id uuid primary key,
    case_id uuid not null references investigation_cases(id),
    request_key varchar(128) unique not null,
    version varchar(64) not null,
    proposal text not null,
    requested_by varchar(64) not null,
    status varchar(16) not null check (status in ('SUBMITTED','APPROVED','REJECTED','CANCELLED','EXECUTED')),
    created_at timestamp with time zone not null
);
create index resolution_case_history on resolution_requests(case_id, created_at, id);

create table resolution_events (
    id bigserial primary key,
    request_id uuid not null references resolution_requests(id),
    status varchar(16) not null,
    actor varchar(64) not null,
    reason varchar(500) not null,
    occurred_at timestamp with time zone not null,
    unique(request_id, status)
);

-- Historical references intentionally survive replacement of the source ledger.
create table resolution_reversals (
    kind varchar(16) not null check (kind in ('PAYMENT','SETTLEMENT','REFUND')),
    source_row bigint not null,
    request_id uuid not null references resolution_requests(id),
    amount numeric(18,2) not null check (amount < 0),
    currency varchar(3) not null,
    primary key(kind, source_row),
    unique(request_id, kind)
);
alter table investigation_cases add column verified_resolution_id uuid unique references resolution_requests(id);

create view effective_payments as select p.* from payments p where not exists
    (select 1 from resolution_reversals r where r.kind='PAYMENT' and r.source_row=p.id);
create view effective_refunds as select f.* from refunds f where not exists
    (select 1 from resolution_reversals r where r.kind='REFUND' and r.source_row=f.id);
create view effective_settlements as select s.* from provider_settlements s where not exists
    (select 1 from resolution_reversals r where r.kind='SETTLEMENT' and r.source_row=s.id);
