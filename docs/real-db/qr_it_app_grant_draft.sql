-- QR-IMPL05 DRAFT (NOT APPLIED). Applied by the runner as jobridge_qr_it_admin after "GRANT" is typed (approval C).
-- Least privilege derived from the three approved SQL catalogs (QrJdbcSql / QrPunchSql / QrAdminSql): no DELETE, no DDL, no other schema.
GRANT SELECT ON jobridge_attendance_qr_it.staff TO 'jobridge_qr_it_app'@'localhost';
GRANT SELECT ON jobridge_attendance_qr_it.terminals TO 'jobridge_qr_it_app'@'localhost';
GRANT SELECT ON jobridge_attendance_qr_it.users TO 'jobridge_qr_it_app'@'localhost';
GRANT SELECT ON jobridge_attendance_qr_it.qr_credentials TO 'jobridge_qr_it_app'@'localhost';
GRANT SELECT ON jobridge_attendance_qr_it.user_schedules TO 'jobridge_qr_it_app'@'localhost';
GRANT SELECT ON jobridge_attendance_qr_it.daily_schedules TO 'jobridge_qr_it_app'@'localhost';
GRANT SELECT, INSERT, UPDATE ON jobridge_attendance_qr_it.attendance TO 'jobridge_qr_it_app'@'localhost';
GRANT SELECT, INSERT, UPDATE ON jobridge_attendance_qr_it.qr_scan_state TO 'jobridge_qr_it_app'@'localhost';
GRANT SELECT, INSERT, UPDATE ON jobridge_attendance_qr_it.qr_terminal_guard TO 'jobridge_qr_it_app'@'localhost';
GRANT SELECT, INSERT ON jobridge_attendance_qr_it.qr_requests TO 'jobridge_qr_it_app'@'localhost';
GRANT SELECT, INSERT ON jobridge_attendance_qr_it.operation_logs TO 'jobridge_qr_it_app'@'localhost';
