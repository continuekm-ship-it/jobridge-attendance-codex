-- CANDIDATE ONLY (QR-IMPL01 stage 1). NOT on the Flyway path (src/main/resources/db/migration).
-- Promotion to V006 requires separate approval (stage 3, real-DB integration):
--   expected-schema.json / MigrationSafetyValidator / C05MigrationVerification update, GRANT, allow-list registration.
-- PRE-D02: 1 table / 8 columns. Missing guard row means DENY (initial row is BLOCKED/INITIAL).
CREATE TABLE `qr_terminal_guard` (
    `terminal_id` BIGINT NOT NULL,
    `guard_state` VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `pending_request_hash` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL DEFAULT NULL,
    `pending_fingerprint` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL DEFAULT NULL,
    `pending_since_epoch_ms` BIGINT NULL DEFAULT NULL,
    `stop_reason` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL DEFAULT NULL,
    `updated_at_epoch_ms` BIGINT NOT NULL,
    `version` BIGINT NOT NULL,
    PRIMARY KEY (`terminal_id`),
    CONSTRAINT `chk_qr_terminal_guard_state` CHECK (guard_state IN ('READY', 'RESERVED', 'PROCESSING', 'RESULT_READY', 'BLOCKED')),
    CONSTRAINT `chk_qr_terminal_guard_reason` CHECK (stop_reason IS NULL OR stop_reason IN ('INITIAL', 'INCONSISTENT', 'UNCERTAIN', 'RECOVERY', 'ADMINISTRATOR')),
    CONSTRAINT `chk_qr_terminal_guard_hash` CHECK (pending_request_hash IS NULL OR pending_request_hash REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT `chk_qr_terminal_guard_fingerprint` CHECK (pending_fingerprint IS NULL OR pending_fingerprint REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT `chk_qr_terminal_guard_pending_all_or_none` CHECK (
        (pending_request_hash IS NULL AND pending_fingerprint IS NULL AND pending_since_epoch_ms IS NULL)
        OR (pending_request_hash IS NOT NULL AND pending_fingerprint IS NOT NULL AND pending_since_epoch_ms IS NOT NULL
            AND pending_since_epoch_ms >= 0 AND pending_since_epoch_ms <= updated_at_epoch_ms)),
    CONSTRAINT `chk_qr_terminal_guard_shape` CHECK (
        (guard_state = 'READY' AND pending_request_hash IS NULL AND stop_reason IS NULL)
        OR (guard_state IN ('RESERVED', 'PROCESSING', 'RESULT_READY') AND pending_request_hash IS NOT NULL AND stop_reason IS NULL)
        OR (guard_state = 'BLOCKED' AND stop_reason IS NOT NULL)),
    CONSTRAINT `chk_qr_terminal_guard_times` CHECK (updated_at_epoch_ms >= 0),
    CONSTRAINT `chk_qr_terminal_guard_version` CHECK (version >= 1),
    CONSTRAINT `fk_qr_terminal_guard_terminal_id` FOREIGN KEY (`terminal_id`) REFERENCES `terminals` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_general_ci;
