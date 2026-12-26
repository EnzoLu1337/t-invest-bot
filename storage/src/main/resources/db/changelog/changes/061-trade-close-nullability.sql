--liquibase formatted sql

--changeset invest:061-trade-close-nullability
alter table digest_trade_close
    drop constraint digest_trade_close_check,
    add constraint digest_trade_close_average_rub_check
        check (average_rub is null or (average_rub > 0 and quantity is not null));

-- The old check rejects every non-fill. A single ALTER makes rollback fail atomically once one exists.
--rollback alter table digest_trade_close drop constraint digest_trade_close_average_rub_check, add constraint digest_trade_close_check check (average_rub > 0 and quantity is not null);
