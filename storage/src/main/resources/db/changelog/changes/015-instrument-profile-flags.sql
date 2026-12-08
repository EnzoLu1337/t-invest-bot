--liquibase formatted sql

--changeset invest:015-instrument-profile-flags
alter table instrument add column qualified_only boolean not null default false, add column fund_focus text;
--rollback alter table instrument drop column fund_focus, drop column qualified_only;
