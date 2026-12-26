--liquibase formatted sql
--changeset invest:064-review-ledger-task
alter table llm_call drop constraint llm_call_task_check,
    add constraint llm_call_task_check check (task in ('DIGEST','IDEAS','SEARCH','EXTRACTION','ASSISTANT','DEEP','REVIEW'));

--rollback alter table llm_call drop constraint llm_call_task_check, add constraint llm_call_task_check check (task in ('DIGEST','IDEAS','SEARCH','EXTRACTION','ASSISTANT','DEEP')) not valid;
