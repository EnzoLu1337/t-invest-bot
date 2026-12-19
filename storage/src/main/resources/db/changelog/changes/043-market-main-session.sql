--liquibase formatted sql
--changeset invest:043-market-main-session
alter table market_bar
    add column main_low numeric(24,9),
    add column main_high numeric(24,9),
    add constraint market_bar_main_range check (
        (main_low is null and main_high is null) or
        (main_low is not null and main_high is not null and board = 'TQBR' and unit = 'CURRENCY'
            and main_low > 0 and close between main_low and main_high)
    );
--rollback alter table market_bar drop constraint market_bar_main_range, drop column main_low, drop column main_high;
