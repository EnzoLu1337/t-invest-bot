--liquibase formatted sql

--changeset invest:051-fundamentals-dividend-yield
alter table fundamentals add column dividend_yield numeric;

--rollback alter table fundamentals drop column dividend_yield;
