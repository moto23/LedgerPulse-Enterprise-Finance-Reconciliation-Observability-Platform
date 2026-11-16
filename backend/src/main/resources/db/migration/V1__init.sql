create table orders (
    id bigserial primary key,
    order_id varchar(64) not null unique,
    customer_id varchar(64) not null,
    order_created_at timestamp with time zone not null,
    amount numeric(18, 2) not null,
    currency varchar(3) not null,
    expected_settlement_date date not null,
    created_at timestamp with time zone not null,
    updated_at timestamp with time zone not null
);

create table payments (
    id bigserial primary key,
    payment_id varchar(64) not null,
    order_id varchar(64),
    provider varchar(64) not null,
    paid_at timestamp with time zone not null,
    amount numeric(18, 2) not null,
    currency varchar(3) not null,
    settlement_id varchar(64),
    created_at timestamp with time zone not null,
    updated_at timestamp with time zone not null
);

create index idx_payments_order_id on payments(order_id);
create index idx_payments_payment_id on payments(payment_id);

create table refunds (
    id bigserial primary key,
    refund_id varchar(64) not null,
    order_id varchar(64),
    payment_id varchar(64),
    refunded_at timestamp with time zone not null,
    amount numeric(18, 2) not null,
    currency varchar(3) not null,
    created_at timestamp with time zone not null,
    updated_at timestamp with time zone not null
);

create index idx_refunds_order_id on refunds(order_id);
create index idx_refunds_payment_id on refunds(payment_id);

create table provider_settlements (
    id bigserial primary key,
    settlement_id varchar(64) not null,
    payment_id varchar(64) not null,
    provider varchar(64) not null,
    settled_at timestamp with time zone not null,
    amount numeric(18, 2) not null,
    currency varchar(3) not null,
    expected_settlement_date date not null,
    created_at timestamp with time zone not null,
    updated_at timestamp with time zone not null
);

create index idx_settlements_payment_id on provider_settlements(payment_id);

create table import_jobs (
    id bigserial primary key,
    import_type varchar(32) not null,
    filename varchar(255) not null,
    status varchar(32) not null,
    rows_processed integer not null default 0,
    message varchar(1000),
    created_at timestamp with time zone not null,
    updated_at timestamp with time zone not null
);

create table reconciliation_runs (
    id bigserial primary key,
    status varchar(32) not null,
    started_at timestamp with time zone not null,
    finished_at timestamp with time zone,
    total_orders integer not null default 0,
    total_payments integer not null default 0,
    exception_count integer not null default 0,
    created_at timestamp with time zone not null,
    updated_at timestamp with time zone not null
);

create table reconciliation_results (
    id bigserial primary key,
    run_id bigint not null references reconciliation_runs(id) on delete cascade,
    status varchar(32) not null,
    order_id varchar(64),
    payment_id varchar(64),
    reason varchar(1000) not null,
    order_amount numeric(18, 2),
    paid_amount numeric(18, 2),
    refunded_amount numeric(18, 2),
    mismatch_amount numeric(18, 2),
    currency varchar(3),
    expected_settlement_date date,
    actual_settlement_at timestamp with time zone,
    created_at timestamp with time zone not null,
    updated_at timestamp with time zone not null
);

create index idx_results_run_status on reconciliation_results(run_id, status);
create index idx_results_order_id on reconciliation_results(order_id);
create index idx_results_payment_id on reconciliation_results(payment_id);

create table audit_logs (
    id bigserial primary key,
    actor varchar(64) not null,
    action varchar(64) not null,
    entity_type varchar(64) not null,
    entity_id varchar(64) not null,
    message varchar(1000) not null,
    created_at timestamp with time zone not null
);
