--liquibase formatted sql

--changeset invest:006-operation-unique-per-account
alter table operation drop constraint operation_broker_op_id_key;
alter table operation add constraint operation_account_broker_op_key unique (account_id, broker_op_id);
--rollback alter table operation drop constraint operation_account_broker_op_key;
--rollback alter table operation add constraint operation_broker_op_id_key unique (broker_op_id);
