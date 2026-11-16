alter table reconciliation_runs add column rule_version varchar(32) not null default '2026.06';
alter table reconciliation_runs add column dataset_snapshot varchar(2000);
alter table reconciliation_runs add column config_hash varchar(64);

alter table reconciliation_results add column operational_status varchar(32) not null default 'OPEN';
alter table reconciliation_results add column assignee varchar(128);
alter table reconciliation_results add column operations_note varchar(1000);
alter table reconciliation_results add column resolution_reason varchar(1000);
alter table reconciliation_results add column resolved_at timestamp with time zone;

create index idx_results_run_operational_status on reconciliation_results(run_id, operational_status);
