-- QR-IMPL08 DRAFT (NOT APPLIED). Applied by the runner as jobridge_staff_it_admin after "GRANT" is typed (approval C).
-- Least privilege derived from StaffManagementSql (staff: SELECT/INSERT/UPDATE, operation_logs: SELECT/INSERT). No DELETE, no DDL.
GRANT SELECT, INSERT, UPDATE ON jobridge_attendance_staff_it.staff TO 'jobridge_staff_it_app'@'localhost';
GRANT SELECT, INSERT ON jobridge_attendance_staff_it.operation_logs TO 'jobridge_staff_it_app'@'localhost';
