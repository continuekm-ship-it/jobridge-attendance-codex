-- IMP-01 / review candidate; approved design, SQL text pending review.
-- Execute only after independent DB and migration operation approval.
-- No seed data. No automatic schema selection.

CREATE TABLE `qr_credentials` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT NOT NULL,
    `token_hash` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `issued_at_epoch_ms` BIGINT NOT NULL,
    `issued_by_staff_id` BIGINT NOT NULL,
    `revoked_at_epoch_ms` BIGINT NULL DEFAULT NULL,
    `revoked_by_staff_id` BIGINT NULL DEFAULT NULL,
    `active_slot` TINYINT GENERATED ALWAYS AS (CASE WHEN revoked_at_epoch_ms IS NULL THEN 1 ELSE NULL END) PERSISTENT,
    PRIMARY KEY (`id`),
    CONSTRAINT `chk_qr_credentials_token_hash` CHECK (token_hash REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT `chk_qr_credentials_revoked_order` CHECK (revoked_at_epoch_ms IS NULL OR revoked_at_epoch_ms >= issued_at_epoch_ms),
    CONSTRAINT `uq_qr_credentials_token_hash` UNIQUE (`token_hash`),
    CONSTRAINT `uq_qr_credentials_active` UNIQUE (`user_id`, `active_slot`),
    KEY `idx_qr_credentials_user_id` (`user_id`),
    CONSTRAINT `fk_qr_credentials_user_id` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
    KEY `idx_qr_credentials_issued_by_staff_id` (`issued_by_staff_id`),
    CONSTRAINT `fk_qr_credentials_issued_by_staff_id` FOREIGN KEY (`issued_by_staff_id`) REFERENCES `staff` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
    KEY `idx_qr_credentials_revoked_by_staff_id` (`revoked_by_staff_id`),
    CONSTRAINT `fk_qr_credentials_revoked_by_staff_id` FOREIGN KEY (`revoked_by_staff_id`) REFERENCES `staff` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_general_ci;

CREATE TABLE `qr_requests` (
    `request_id` VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `terminal_id` BIGINT NOT NULL,
    `request_fingerprint` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `user_id` BIGINT NULL DEFAULT NULL,
    `attendance_id` BIGINT NULL DEFAULT NULL,
    `result_code` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `result_type` VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL DEFAULT NULL,
    `actual_at_epoch_s` BIGINT NULL DEFAULT NULL,
    `processed_at_epoch_ms` BIGINT NOT NULL,
    `result_snapshot` LONGTEXT NULL DEFAULT NULL,
    PRIMARY KEY (`request_id`),
    CONSTRAINT `chk_qr_requests_request_fingerprint` CHECK (request_fingerprint REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT `chk_qr_requests_snapshot_json` CHECK (result_snapshot IS NULL OR JSON_VALID(result_snapshot) = 1),
    CONSTRAINT `chk_qr_requests_result_type` CHECK (result_type IS NULL OR result_type IN ('CHECK_IN', 'CHECK_OUT')),
    CONSTRAINT `chk_qr_requests_result_shape` CHECK ((result_type IS NULL AND actual_at_epoch_s IS NULL) OR (result_type IS NOT NULL AND user_id IS NOT NULL AND attendance_id IS NOT NULL AND actual_at_epoch_s IS NOT NULL AND result_snapshot IS NOT NULL)),
    KEY `idx_qr_requests_processed` (`processed_at_epoch_ms`),
    KEY `idx_qr_requests_terminal_id` (`terminal_id`),
    CONSTRAINT `fk_qr_requests_terminal_id` FOREIGN KEY (`terminal_id`) REFERENCES `terminals` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
    KEY `idx_qr_requests_user_id` (`user_id`),
    CONSTRAINT `fk_qr_requests_user_id` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
    KEY `idx_qr_requests_attendance_id` (`attendance_id`),
    CONSTRAINT `fk_qr_requests_attendance_id` FOREIGN KEY (`attendance_id`) REFERENCES `attendance` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_general_ci;

CREATE TABLE `qr_scan_state` (
    `user_id` BIGINT NOT NULL,
    `last_success_at_epoch_ms` BIGINT NOT NULL,
    PRIMARY KEY (`user_id`),
    CONSTRAINT `fk_qr_scan_state_user_id` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_general_ci;
