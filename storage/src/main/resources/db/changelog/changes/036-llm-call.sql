--liquibase formatted sql
--changeset invest:036-llm-call
create table llm_call (
    id bigint generated always as identity primary key,
    started_at timestamptz not null,
    moscow_day date not null,
    task text not null check (task in ('DIGEST', 'IDEAS', 'SEARCH', 'EXTRACTION')),
    model text,
    successful boolean,
    cost_usd numeric(24, 12) check (cost_usd >= 0),
    estimated boolean not null default false check (not estimated or cost_usd is not null),
    tokens_in integer check (tokens_in >= 0),
    tokens_out integer check (tokens_out >= 0),
    tokens_cached integer check (tokens_cached between 0 and tokens_in)
);
create index llm_call_day on llm_call (moscow_day);

--rollback drop table llm_call;
