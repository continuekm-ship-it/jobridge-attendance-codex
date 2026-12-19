-- QR-IMPL23 DRAFT (NOT APPLIED). Needs its own approval (C-type). Run ONCE as the MariaDB root account in the mariadb client on the home PC (127.0.0.1:3307).
-- Creates a NEW, dedicated, disposable schema for the local integration of the real application (separate entry) and two accounts.
-- It does not touch dev/test/cd_it/common_it, the qr_it / staff_it / app_it schemas, or any existing data.
-- Passwords: replace <ADMIN_PASSWORD> / <APP_PASSWORD> by typing in the console only. Use throw-away values used nowhere else.
-- Never save this file with real passwords, never paste them in chat, never upload them.
CREATE DATABASE jobridge_attendance_local_it CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
CREATE USER 'jobridge_local_it_admin'@'localhost' IDENTIFIED BY '<ADMIN_PASSWORD>';
CREATE USER 'jobridge_local_it_app'@'localhost' IDENTIFIED BY '<APP_PASSWORD>';
-- Setup account for this schema only: DDL, the one-time settings seed, granting the app account (this schema only). The running application never uses it.
GRANT CREATE, ALTER, DROP, INDEX, REFERENCES, TRIGGER, SELECT, INSERT, UPDATE, DELETE ON jobridge_attendance_local_it.* TO 'jobridge_local_it_admin'@'localhost' WITH GRANT OPTION;
