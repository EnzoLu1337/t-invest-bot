--liquibase formatted sql
--changeset invest:041-digest-trade
alter table digest_recommendation
    drop constraint digest_recommendation_action_check,
    add constraint digest_recommendation_action_check check (action in ('WATCH','HOLD','AVOID','CANCEL','BUY','SELL')),
    drop constraint digest_recommendation_evidence_check,
    add constraint digest_recommendation_evidence_check check (
        jsonb_typeof(evidence) = 'array' and (jsonb_array_length(evidence) > 0 or blocks <> '[]'::jsonb)
    ),
    add column trade_terms jsonb,
    add constraint digest_recommendation_trade_check check (
        (trade_terms is not null) = (action in ('BUY','SELL') and blocks = '[]'::jsonb)
    );

--rollback alter table digest_recommendation drop constraint digest_recommendation_trade_check, drop column trade_terms, drop constraint digest_recommendation_evidence_check, add constraint digest_recommendation_evidence_check check (jsonb_array_length(evidence) > 0), drop constraint digest_recommendation_action_check, add constraint digest_recommendation_action_check check (action in ('WATCH','HOLD','AVOID','CANCEL'));
