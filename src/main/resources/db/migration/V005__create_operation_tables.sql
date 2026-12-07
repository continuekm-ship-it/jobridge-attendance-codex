-- IMP-01 / review candidate; approved design, SQL text pending review.
-- Execute only after independent DB and migration operation approval.
-- No seed data. No automatic schema selection.

CREATE TABLE `operation_logs` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `operated_at_epoch_ms` BIGINT NOT NULL,
    `actor_type` VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `actor_id` BIGINT NULL DEFAULT NULL,
    `operation_type` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `target_type` VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL DEFAULT NULL,
    `target_id` VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL DEFAULT NULL,
    `result` VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `reason_code` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL DEFAULT NULL,
    `source_address` VARCHAR(45) NULL DEFAULT NULL,
    `details` VARCHAR(1000) NULL DEFAULT NULL,
    PRIMARY KEY (`id`),
    CONSTRAINT `chk_operation_logs_result` CHECK (result IN ('SUCCESS', 'FAILURE')),
    KEY `idx_operation_logs_time` (`operated_at_epoch_ms`, `id`)
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_general_ci;

CREATE TABLE `settings` (
    `key` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `value` TEXT NOT NULL,
    `updated_by_staff_id` BIGINT NOT NULL,
    `version` BIGINT NOT NULL DEFAULT 1,
    `updated_at_epoch_ms` BIGINT NOT NULL,
    PRIMARY KEY (`key`),
    CONSTRAINT `chk_settings_version` CHECK (version >= 1),
    KEY `idx_settings_updated_by_staff_id` (`updated_by_staff_id`),
    CONSTRAINT `fk_settings_updated_by_staff_id` FOREIGN KEY (`updated_by_staff_id`) REFERENCES `staff` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_general_ci;

CREATE TABLE `backup_history` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `execution_type` VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `executed_by_staff_id` BIGINT NULL DEFAULT NULL,
    `started_at_epoch_ms` BIGINT NOT NULL,
    `finished_at_epoch_ms` BIGINT NULL DEFAULT NULL,
    `file_name` VARCHAR(255) NULL DEFAULT NULL,
    `file_size` BIGINT NULL DEFAULT NULL,
    `file_hash` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL DEFAULT NULL,
    `result` VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `integrity_result` VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL DEFAULT NULL,
    `error_code` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL DEFAULT NULL,
    PRIMARY KEY (`id`),
    CONSTRAINT `chk_backup_history_execution_type` CHECK (execution_type IN ('AUTO', 'MANUAL')),
    CONSTRAINT `chk_backup_history_result` CHECK (result IN ('RUNNING', 'SUCCESS', 'FAILURE')),
    CONSTRAINT `chk_backup_history_file_size` CHECK (file_size IS NULL OR file_size >= 0),
    CONSTRAINT `chk_backup_history_file_hash` CHECK (file_hash IS NULL OR file_hash REGEXP '^[0-9a-f]{64}$'),
    KEY `idx_backup_history_started` (`started_at_epoch_ms`, `id`),
    KEY `idx_backup_history_executed_by_staff_id` (`executed_by_staff_id`),
    CONSTRAINT `fk_backup_history_executed_by_staff_id` FOREIGN KEY (`executed_by_staff_id`) REFERENCES `staff` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_general_ci;
