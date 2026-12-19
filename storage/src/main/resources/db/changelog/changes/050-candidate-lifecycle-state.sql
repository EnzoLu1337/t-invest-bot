--liquibase formatted sql

--changeset invest:050-candidate-lifecycle-state
alter table candidate_lifecycle add column fingerprint text not null default '';

--rollback alter table candidate_lifecycle drop column fingerprint;
