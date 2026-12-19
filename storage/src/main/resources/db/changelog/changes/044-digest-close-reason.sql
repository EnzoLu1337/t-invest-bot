--liquibase formatted sql
--changeset invest:044-digest-close-reason
alter table digest_trade_close add column reason text;
update digest_trade_close set reason = case when quantity is null then 'EXPIRED' else 'EXECUTED' end;
alter table digest_trade_close alter column reason set not null,
    add constraint digest_trade_close_reason check (
        (reason = 'EXECUTED' and quantity is not null) or
        (reason in ('EXPIRED', 'INVALIDATED') and quantity is null and average_rub is null)
    );

--rollback alter table digest_trade_close drop constraint digest_trade_close_reason, drop column reason;
