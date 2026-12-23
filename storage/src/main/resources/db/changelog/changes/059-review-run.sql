--liquibase formatted sql

--changeset invest:059-review-run
alter table digest_run
    drop constraint digest_run_kind_check,
    add constraint digest_run_kind_check check (kind in ('MANUAL', 'SCHEDULED', 'STARTUP', 'REVIEW')),
    drop constraint digest_run_role_check,
    add constraint digest_run_role_check check (role in ('OFFICIAL', 'PREVIEW', 'REVIEW'));

--rollback alter table digest_run
--rollback     drop constraint digest_run_kind_check,
--rollback     add constraint digest_run_kind_check check (kind in ('MANUAL', 'SCHEDULED', 'STARTUP')),
--rollback     drop constraint digest_run_role_check,
--rollback     add constraint digest_run_role_check check (role in ('OFFICIAL', 'PREVIEW'));
