-- POC-04: Incremental schema migration

ALTER TABLE poc_flyway_users
    ADD COLUMN status VARCHAR(20)
        NOT NULL DEFAULT 'ACTIVE';
