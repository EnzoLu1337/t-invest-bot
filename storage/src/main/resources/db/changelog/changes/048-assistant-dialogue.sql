--liquibase formatted sql
--changeset invest:048-assistant-dialogue
create table assistant_dialogue (
    id bigint generated always as identity primary key,
    topics text not null check (topics <> ''),
    instrument varchar(64),
    signals text not null check (signals <> '')
);

--rollback drop table assistant_dialogue;
