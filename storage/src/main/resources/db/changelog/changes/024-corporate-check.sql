--liquibase formatted sql
--changeset invest:024-corporate-check
create table corporate_check (
  id bigint generated always as identity primary key,
  uid text not null, kind text not null check (kind in ('DIVIDEND','REPORT')),
  attempted_at timestamptz not null, completed_at timestamptz not null,
  from_date date not null, through_date date not null,
  batch_id bigint references corporate_batch(id),
  failure text check (failure in ('INVALID','UNAVAILABLE','AUTH','QUOTA')),
  check ((batch_id is null) <> (failure is null)),
  check (completed_at >= attempted_at and through_date >= from_date),
  unique(uid, kind, attempted_at)
);
create index corporate_check_as_of on corporate_check(uid,kind,completed_at desc,id desc);
--rollback drop table corporate_check;
