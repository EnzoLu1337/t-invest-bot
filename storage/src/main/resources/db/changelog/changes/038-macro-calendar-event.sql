--liquibase formatted sql
--changeset invest:038-macro-calendar-event
create table macro_calendar_event (
    kind text not null check (kind in ('CPI', 'ANNOUNCED', 'CANCELLED')),
    source_id bigint not null check (source_id > 0),
    published_at timestamptz not null,
    event_day date not null,
    detail varchar(11) not null,
    primary key (kind, source_id, event_day, detail)
);
create index macro_calendar_recent on macro_calendar_event (published_at desc, event_day desc);

--rollback drop table macro_calendar_event;
