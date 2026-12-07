-- IMP-01 / review candidate; approved design, SQL text pending review.
-- Execute only after independent DB and migration operation approval.
-- No seed data. No automatic schema selection.

CREATE TABLE `user_schedules` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT NOT NULL,
    `effective_from_date` DATE NOT NULL,
    `start_time` TIME(0) NULL DEFAULT NULL,
    `end_time` TIME(0) NULL DEFAULT NULL,
    `updated_by_staff_id` BIGINT NOT NULL,
    `version` BIGINT NOT NULL DEFAULT 1,
    `created_at_epoch_ms` BIGINT NOT NULL,
    `updated_at_epoch_ms` BIGINT NOT NULL,
    PRIMARY KEY (`id`),
    CONSTRAINT `chk_user_schedules_start_time` CHECK (start_time IS NULL OR (start_time BETWEEN '00:00:00' AND '23:59:00' AND SECOND(start_time) = 0)),
    CONSTRAINT `chk_user_schedules_end_time` CHECK (end_time IS NULL OR (end_time BETWEEN '00:00:00' AND '23:59:00' AND SECOND(end_time) = 0)),
    CONSTRAINT `chk_user_schedules_time_order` CHECK (start_time IS NULL OR end_time IS NULL OR start_time <= end_time),
    CONSTRAINT `chk_user_schedules_version` CHECK (version >= 1),
    CONSTRAINT `uq_user_schedules_user_date` UNIQUE (`user_id`, `effective_from_date`),
    CONSTRAINT `fk_user_schedules_user_id` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
    KEY `idx_user_schedules_updated_by_staff_id` (`updated_by_staff_id`),
    CONSTRAINT `fk_user_schedules_updated_by_staff_id` FOREIGN KEY (`updated_by_staff_id`) REFERENCES `staff` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_general_ci;

CREATE TABLE `daily_schedules` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT NOT NULL,
    `schedule_date` DATE NOT NULL,
    `start_time` TIME(0) NULL DEFAULT NULL,
    `end_time` TIME(0) NULL DEFAULT NULL,
    `updated_by_staff_id` BIGINT NOT NULL,
    `version` BIGINT NOT NULL DEFAULT 1,
    `created_at_epoch_ms` BIGINT NOT NULL,
    `updated_at_epoch_ms` BIGINT NOT NULL,
    PRIMARY KEY (`id`),
    CONSTRAINT `chk_daily_schedules_start_time` CHECK (start_time IS NULL OR (start_time BETWEEN '00:00:00' AND '23:59:00' AND SECOND(start_time) = 0)),
    CONSTRAINT `chk_daily_schedules_end_time` CHECK (end_time IS NULL OR (end_time BETWEEN '00:00:00' AND '23:59:00' AND SECOND(end_time) = 0)),
    CONSTRAINT `chk_daily_schedules_time_order` CHECK (start_time IS NULL OR end_time IS NULL OR start_time <= end_time),
    CONSTRAINT `chk_daily_schedules_version` CHECK (version >= 1),
    CONSTRAINT `uq_daily_schedules_user_date` UNIQUE (`user_id`, `schedule_date`),
    CONSTRAINT `fk_daily_schedules_user_id` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
    KEY `idx_daily_schedules_updated_by_staff_id` (`updated_by_staff_id`),
    CONSTRAINT `fk_daily_schedules_updated_by_staff_id` FOREIGN KEY (`updated_by_staff_id`) REFERENCES `staff` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_general_ci;

CREATE TABLE `user_status_history` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT NOT NULL,
    `effective_from_date` DATE NOT NULL,
    `status` VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `enrollment_start_date` DATE NOT NULL,
    `enrollment_end_date` DATE NULL DEFAULT NULL,
    `recorded_by_staff_id` BIGINT NOT NULL,
    `recorded_at_epoch_ms` BIGINT NOT NULL,
    PRIMARY KEY (`id`),
    CONSTRAINT `chk_user_status_history_status` CHECK (status IN ('ACTIVE', 'SUSPENDED', 'GRADUATED', 'ENDED')),
    CONSTRAINT `chk_user_status_history_period` CHECK (enrollment_end_date IS NULL OR enrollment_end_date >= enrollment_start_date),
    KEY `idx_user_status_history_user_effective` (`user_id`, `effective_from_date`, `recorded_at_epoch_ms`, `id`),
    CONSTRAINT `fk_user_status_history_user_id` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
    KEY `idx_user_status_history_recorded_by_staff_id` (`recorded_by_staff_id`),
    CONSTRAINT `fk_user_status_history_recorded_by_staff_id` FOREIGN KEY (`recorded_by_staff_id`) REFERENCES `staff` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_general_ci;
