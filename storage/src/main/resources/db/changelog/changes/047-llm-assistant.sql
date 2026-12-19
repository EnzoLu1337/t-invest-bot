--liquibase formatted sql
--changeset invest:047-llm-assistant
alter table llm_call drop constraint llm_call_task_check,
    add constraint llm_call_task_check check (task in ('DIGEST','IDEAS','SEARCH','EXTRACTION','ASSISTANT','DEEP'));

--rollback alter table llm_call drop constraint llm_call_task_check, add constraint llm_call_task_check check (task in ('DIGEST','IDEAS','SEARCH','EXTRACTION')) not valid;
