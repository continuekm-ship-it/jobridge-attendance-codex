
-- POC-03 MariaDB database setup

CREATE DATABASE IF NOT EXISTS jobridge_attendance_poc
    DEFAULT CHARACTER SET utf8mb4
    COLLATE utf8mb4_general_ci;

USE jobridge_attendance_poc;

CREATE TABLE IF NOT EXISTS poc_users (
    id BIGINT NOT NULL AUTO_INCREMENT,
    name VARCHAR(100) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    version BIGINT NOT NULL DEFAULT 1,
    created_at BIGINT NOT NULL,
    updated_at BIGINT NOT NULL,

    PRIMARY KEY (id),

    CONSTRAINT chk_poc_users_status
        CHECK (status IN ('ACTIVE', 'INACTIVE')),

    CONSTRAINT chk_poc_users_version
        CHECK (version >= 1)

) ENGINE=InnoDB
  DEFAULT CHARSET=utf8mb4
  COLLATE=utf8mb4_general_ci;
