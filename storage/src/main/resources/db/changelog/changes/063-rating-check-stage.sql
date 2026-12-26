--liquibase formatted sql

--changeset invest:063-rating-check-stage
alter table issue_rating_check add column check_stage text
    check (check_stage in (
        'CONNECTION', 'BUSY', 'BROWSER_START', 'NAVIGATION', 'CHALLENGE', 'TIMEOUT',
        'SEARCH_FAILED', 'REGISTRY_ERROR', 'INVALID_ENVELOPE', 'PARSER_REJECTED',
        'AGENCY_UNAVAILABLE', 'AGENCY_MISMATCH', 'AGENCY_BUDGET', 'NO_RATING',
        'INFORMATIONAL', 'CONFIRMED'
    ));

--rollback alter table issue_rating_check drop column check_stage;
