-- QR-IMPL15 DRAFT (NOT APPLIED). Applied by the runner as jobridge_app_it_admin after "GRANT" is typed (approval C).
-- Least privilege derived from the UserJdbcSql / ScheduleJdbcSql / AttendanceJdbcSql / ReadModelJdbcSql / OperationsJdbcSql catalogs. No DELETE, no DDL.
-- A DB-free test (AppRealDbGrantTests) fails if this list differs from what the catalogs need.
GRANT SELECT, INSERT, UPDATE ON jobridge_attendance_app_it.attendance TO 'jobridge_app_it_app'@'localhost';
GRANT SELECT, INSERT ON jobridge_attendance_app_it.attendance_history TO 'jobridge_app_it_app'@'localhost';
GRANT SELECT ON jobridge_attendance_app_it.backup_history TO 'jobridge_app_it_app'@'localhost';
GRANT SELECT, INSERT, UPDATE ON jobridge_attendance_app_it.daily_schedules TO 'jobridge_app_it_app'@'localhost';
GRANT SELECT, INSERT ON jobridge_attendance_app_it.operation_logs TO 'jobridge_app_it_app'@'localhost';
GRANT SELECT, UPDATE ON jobridge_attendance_app_it.qr_credentials TO 'jobridge_app_it_app'@'localhost';
GRANT SELECT, UPDATE ON jobridge_attendance_app_it.settings TO 'jobridge_app_it_app'@'localhost';
GRANT SELECT ON jobridge_attendance_app_it.staff TO 'jobridge_app_it_app'@'localhost';
GRANT SELECT, INSERT, UPDATE ON jobridge_attendance_app_it.user_schedules TO 'jobridge_app_it_app'@'localhost';
GRANT SELECT, INSERT ON jobridge_attendance_app_it.user_status_history TO 'jobridge_app_it_app'@'localhost';
GRANT SELECT, INSERT, UPDATE ON jobridge_attendance_app_it.users TO 'jobridge_app_it_app'@'localhost';
