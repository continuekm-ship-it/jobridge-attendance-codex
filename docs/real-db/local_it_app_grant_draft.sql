-- QR-IMPL23 DRAFT (NOT APPLIED). Applied by the provision runner as jobridge_local_it_admin after "GRANT" is typed.
-- Least privilege derived from the union catalog of the local-integration entry. No DELETE, no DDL.
-- A DB-free test (LocalIntegrationGrantTests) fails if this list differs from what the catalog needs.
GRANT SELECT, INSERT, UPDATE ON jobridge_attendance_local_it.attendance TO 'jobridge_local_it_app'@'localhost';
GRANT SELECT, INSERT ON jobridge_attendance_local_it.attendance_history TO 'jobridge_local_it_app'@'localhost';
GRANT SELECT ON jobridge_attendance_local_it.backup_history TO 'jobridge_local_it_app'@'localhost';
GRANT SELECT, INSERT, UPDATE ON jobridge_attendance_local_it.daily_schedules TO 'jobridge_local_it_app'@'localhost';
GRANT SELECT, INSERT ON jobridge_attendance_local_it.operation_logs TO 'jobridge_local_it_app'@'localhost';
GRANT SELECT, INSERT, UPDATE ON jobridge_attendance_local_it.qr_credentials TO 'jobridge_local_it_app'@'localhost';
GRANT SELECT, INSERT ON jobridge_attendance_local_it.qr_requests TO 'jobridge_local_it_app'@'localhost';
GRANT SELECT, INSERT, UPDATE ON jobridge_attendance_local_it.qr_scan_state TO 'jobridge_local_it_app'@'localhost';
GRANT SELECT, INSERT, UPDATE ON jobridge_attendance_local_it.qr_terminal_guard TO 'jobridge_local_it_app'@'localhost';
GRANT SELECT, UPDATE ON jobridge_attendance_local_it.settings TO 'jobridge_local_it_app'@'localhost';
GRANT SELECT, INSERT, UPDATE ON jobridge_attendance_local_it.staff TO 'jobridge_local_it_app'@'localhost';
GRANT SELECT, INSERT, UPDATE ON jobridge_attendance_local_it.terminals TO 'jobridge_local_it_app'@'localhost';
GRANT SELECT, INSERT, UPDATE ON jobridge_attendance_local_it.user_schedules TO 'jobridge_local_it_app'@'localhost';
GRANT SELECT, INSERT ON jobridge_attendance_local_it.user_status_history TO 'jobridge_local_it_app'@'localhost';
GRANT SELECT, INSERT, UPDATE ON jobridge_attendance_local_it.users TO 'jobridge_local_it_app'@'localhost';
