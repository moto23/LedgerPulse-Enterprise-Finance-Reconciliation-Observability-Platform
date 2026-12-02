alter table reconciliation_runs add column requested_by varchar(64) not null default 'system';
alter table reconciliation_runs add column execution_started_at timestamp with time zone;

-- Pre-upgrade STARTED runs may have already attempted execution.
update reconciliation_runs set execution_started_at = started_at where status = 'STARTED';

insert into app_locks (lock_name, owner, created_at, updated_at)
values ('reconciliation-admission', 'database', current_timestamp, current_timestamp);

insert into app_locks (lock_name, owner, created_at, updated_at)
select 'reconciliation-execution', 'database', current_timestamp, current_timestamp
where not exists (select 1 from app_locks where lock_name = 'reconciliation-execution');
