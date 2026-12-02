create table if not exists public.workspace_catalog (
    schema_name varchar(40) primary key,
    expires_at timestamp with time zone
);

insert into public.workspace_catalog (schema_name, expires_at)
select 'public', null
where not exists (select 1 from public.workspace_catalog where schema_name = 'public');
