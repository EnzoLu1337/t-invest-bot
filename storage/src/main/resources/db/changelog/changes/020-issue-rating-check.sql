--liquibase formatted sql

--changeset invest:020-issue-rating-check
create table issue_rating_check (
    isin text not null check (isin ~ '^[A-Z]{2}[A-Z0-9]{9}[0-9]$'),
    checked_at timestamptz not null,
    -- SQL NULL records an unsuccessful attempt, [] a successful search with no matches.
    observations jsonb check (jsonb_typeof(observations) = 'array'),
    primary key (isin, checked_at)
);
--rollback drop table issue_rating_check;
