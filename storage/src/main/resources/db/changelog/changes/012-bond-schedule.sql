--liquibase formatted sql

--changeset invest:012-bond-schedule
create table bond_schedule (
    secid      text        primary key,
    face_unit  text        not null,
    schedule   jsonb       not null,
    fetched_at timestamptz not null
);
--rollback drop table bond_schedule;
