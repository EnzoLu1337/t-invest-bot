--liquibase formatted sql
--changeset invest:062b-instrument-bond-tick
alter table instrument add column bond_tick_points numeric(24,9) check (bond_tick_points > 0);
--rollback alter table instrument drop column bond_tick_points;
