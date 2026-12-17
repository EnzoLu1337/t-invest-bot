--liquibase formatted sql

--changeset invest:035-candidate-excerpt
create table candidate_excerpt (
    day date not null,
    article_id integer not null check (article_id > 0),
    source text not null check (source in ('ISS', 'WEBSITE')),
    quote text not null check (length(btrim(quote)) between 1 and 300),
    fetched_at timestamptz not null,
    primary key (day, article_id, source),
    check (day = (fetched_at at time zone 'Europe/Moscow')::date)
);

--rollback drop table candidate_excerpt;
