-- IMP-01 / review candidate; approved design, SQL text pending review.
-- Execute only after independent DB and migration operation approval.
-- No seed data. No automatic schema selection.

CREATE TABLE `users` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `name` VARCHAR(100) NOT NULL,
    `name_kana` VARCHAR(100) NULL DEFAULT NULL,
    `enrollment_start_date` DATE NOT NULL,
    `enrollment_end_date` DATE NULL DEFAULT NULL,
    `status` VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `version` BIGINT NOT NULL DEFAULT 1,
    `created_at_epoch_ms` BIGINT NOT NULL,
    `updated_at_epoch_ms` BIGINT NOT NULL,
    PRIMARY KEY (`id`),
    CONSTRAINT `chk_users_status` CHECK (status IN ('ACTIVE', 'SUSPENDED', 'GRADUATED', 'ENDED')),
    CONSTRAINT `chk_users_period` CHECK (enrollment_end_date IS NULL OR enrollment_end_date >= enrollment_start_date),
    CONSTRAINT `chk_users_version` CHECK (version >= 1),
    KEY `idx_users_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_general_ci;

CREATE TABLE `staff` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `login_id` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `name` VARCHAR(100) NOT NULL,
    `password_hash` VARCHAR(512) NOT NULL,
    `role` VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `is_active` TINYINT NOT NULL,
    `must_change_password` TINYINT NOT NULL DEFAULT 1,
    `failed_login_count` INT NOT NULL DEFAULT 0,
    `locked_until_epoch_ms` BIGINT NULL DEFAULT NULL,
    `auth_version` BIGINT NOT NULL DEFAULT 1,
    `version` BIGINT NOT NULL DEFAULT 1,
    `created_at_epoch_ms` BIGINT NOT NULL,
    `updated_at_epoch_ms` BIGINT NOT NULL,
    PRIMARY KEY (`id`),
    CONSTRAINT `chk_staff_login_id` CHECK (login_id REGEXP '^[a-z0-9._-]{1,64}$' AND CHAR_LENGTH(login_id) = CHAR_LENGTH(TRIM(login_id))),
    CONSTRAINT `chk_staff_role` CHECK (role IN ('ADMIN', 'STAFF')),
    CONSTRAINT `chk_staff_is_active` CHECK (is_active IN (0, 1)),
    CONSTRAINT `chk_staff_must_change_password` CHECK (must_change_password IN (0, 1)),
    CONSTRAINT `chk_staff_failed_login_count` CHECK (failed_login_count >= 0),
    CONSTRAINT `chk_staff_auth_version` CHECK (auth_version >= 1),
    CONSTRAINT `chk_staff_version` CHECK (version >= 1),
    CONSTRAINT `uq_staff_login_id` UNIQUE (`login_id`)
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_general_ci;

CREATE TABLE `terminals` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `terminal_name` VARCHAR(100) NOT NULL,
    `token_hash` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `is_active` TINYINT NOT NULL,
    `issued_at_epoch_ms` BIGINT NOT NULL,
    `expires_at_epoch_ms` BIGINT NOT NULL,
    `registered_by_staff_id` BIGINT NOT NULL,
    `revoked_at_epoch_ms` BIGINT NULL DEFAULT NULL,
    `revoked_by_staff_id` BIGINT NULL DEFAULT NULL,
    `version` BIGINT NOT NULL DEFAULT 1,
    PRIMARY KEY (`id`),
    CONSTRAINT `chk_terminals_token_hash` CHECK (token_hash REGEXP '^[0-9a-f]{64}$'),
    CONSTRAINT `chk_terminals_is_active` CHECK (is_active IN (0, 1)),
    CONSTRAINT `chk_terminals_revoked_order` CHECK (revoked_at_epoch_ms IS NULL OR revoked_at_epoch_ms >= issued_at_epoch_ms),
    CONSTRAINT `chk_terminals_expiry` CHECK (expires_at_epoch_ms > issued_at_epoch_ms),
    CONSTRAINT `chk_terminals_version` CHECK (version >= 1),
    CONSTRAINT `uq_terminals_token_hash` UNIQUE (`token_hash`),
    KEY `idx_terminals_registered_by_staff_id` (`registered_by_staff_id`),
    CONSTRAINT `fk_terminals_registered_by_staff_id` FOREIGN KEY (`registered_by_staff_id`) REFERENCES `staff` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
    KEY `idx_terminals_revoked_by_staff_id` (`revoked_by_staff_id`),
    CONSTRAINT `fk_terminals_revoked_by_staff_id` FOREIGN KEY (`revoked_by_staff_id`) REFERENCES `staff` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_general_ci;
