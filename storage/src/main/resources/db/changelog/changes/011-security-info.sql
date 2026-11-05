--liquibase formatted sql

--changeset invest:011-security-info
create table security_info (
    secid                 text        primary key,
    emitter_id            text,
    bond_type             text,
    bond_subtype          text,
    has_default           boolean     not null,
    has_technical_default boolean     not null,
    fetched_at            timestamptz not null
);
--rollback drop table security_info;
