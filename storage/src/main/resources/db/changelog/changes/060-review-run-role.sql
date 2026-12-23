--liquibase formatted sql

--changeset invest:060-review-run-role
alter table digest_run
    drop constraint digest_run_role_check,
    add constraint digest_run_role_check check (role in ('OFFICIAL', 'PREVIEW', 'REVIEW'));

--rollback alter table digest_run drop constraint digest_run_role_check, add constraint digest_run_role_check check (role in ('OFFICIAL', 'PREVIEW'));
