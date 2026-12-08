--liquibase formatted sql

--changeset invest:014-security-info-profile
alter table security_info add column security_type text, add column sec_subtype text, add column qualified_only boolean;
delete from security_info;
--rollback alter table security_info drop column qualified_only, drop column sec_subtype, drop column security_type;
