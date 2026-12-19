-- QR-IMPL15 DRAFT (NOT APPLIED). 12/22, approval C only. Run ONCE as the MariaDB root account in the mariadb client on the home PC (127.0.0.1:3307).
-- Creates a NEW, dedicated, disposable schema for the combined users / schedules / attendance / read-model / operations real-DB test (slices 2-6).
-- It does not touch dev/test/cd_it/common_it, the qr_it / staff_it schemas, or any existing data.
-- Passwords: replace <ADMIN_PASSWORD> / <APP_PASSWORD> by typing in the console only. Use throw-away values used nowhere else.
-- Never save this file with real passwords, never paste them in chat, never upload them.
CREATE DATABASE jobridge_attendance_app_it CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
CREATE USER 'jobridge_app_it_admin'@'localhost' IDENTIFIED BY '<ADMIN_PASSWORD>';
CREATE USER 'jobridge_app_it_app'@'localhost' IDENTIFIED BY '<APP_PASSWORD>';
-- Schema-owner for the test only: DDL, fixtures, wiping between scenario groups (TRUNCATE), failure-injection triggers, granting the app account (this schema only).
GRANT CREATE, ALTER, DROP, INDEX, REFERENCES, TRIGGER, SELECT, INSERT, UPDATE, DELETE ON jobridge_attendance_app_it.* TO 'jobridge_app_it_admin'@'localhost' WITH GRANT OPTION;
