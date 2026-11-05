--liquibase formatted sql

--changeset invest:010-g-curve-point
create table g_curve_point (
    trading_date  date           not null,
    tenor_years   numeric(24, 9) not null check (tenor_years > 0),
    yield_percent numeric(24, 9) not null,
    primary key (trading_date, tenor_years)
);
--rollback drop table g_curve_point;
