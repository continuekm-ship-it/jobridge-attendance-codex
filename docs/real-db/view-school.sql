-- JOBRIDGE school isolated instance: READ-ONLY look (SELECT only). No hash, token or password columns are selected.
-- Run only through view-school.ps1 (it refuses any non-SELECT word). ASCII only on purpose.
SET time_zone = '+09:00';
SELECT 'Server' AS item, VERSION() AS v1, DATABASE() AS v2, @@port AS v3, @@datadir AS v4;
SELECT 'Row counts' AS section;
SELECT 'users' AS tbl, COUNT(*) AS n FROM users
UNION ALL SELECT 'staff', COUNT(*) FROM staff
UNION ALL SELECT 'terminals', COUNT(*) FROM terminals
UNION ALL SELECT 'user_schedules', COUNT(*) FROM user_schedules
UNION ALL SELECT 'daily_schedules', COUNT(*) FROM daily_schedules
UNION ALL SELECT 'attendance', COUNT(*) FROM attendance
UNION ALL SELECT 'attendance_history', COUNT(*) FROM attendance_history
UNION ALL SELECT 'qr_credentials', COUNT(*) FROM qr_credentials
UNION ALL SELECT 'qr_requests', COUNT(*) FROM qr_requests
UNION ALL SELECT 'qr_terminal_guard', COUNT(*) FROM qr_terminal_guard
UNION ALL SELECT 'operation_logs', COUNT(*) FROM operation_logs;
SELECT 'users (fictional)' AS section;
SELECT id, name, name_kana, enrollment_start_date AS start_date, status, version,
       FROM_UNIXTIME(created_at_epoch_ms/1000) AS created_jst FROM users ORDER BY id;
SELECT 'staff (no password hash)' AS section;
SELECT id, login_id, name, role, is_active, must_change_password, failed_login_count, version FROM staff ORDER BY id;
SELECT 'terminals (no token hash)' AS section;
SELECT id, terminal_name, is_active, FROM_UNIXTIME(issued_at_epoch_ms/1000) AS issued_jst,
       FROM_UNIXTIME(expires_at_epoch_ms/1000) AS expires_jst, revoked_at_epoch_ms IS NOT NULL AS revoked FROM terminals ORDER BY id;
SELECT 'base schedules' AS section;
SELECT id, user_id, effective_from_date, start_time, end_time, version FROM user_schedules ORDER BY user_id, effective_from_date;
SELECT 'attendance' AS section;
SELECT id, user_id, attendance_date, attendance_type AS type, scheduled_start_time AS plan_start, scheduled_end_time AS plan_end,
       schedule_source AS plan_src, FROM_UNIXTIME(actual_start_at_epoch_s) AS start_jst, FROM_UNIXTIME(actual_end_at_epoch_s) AS end_jst,
       start_method, end_method, terminal_id, is_deleted AS deleted, version
FROM attendance ORDER BY attendance_date DESC, id DESC LIMIT 50;
SELECT 'qr_credentials (no token hash)' AS section;
SELECT id, user_id, FROM_UNIXTIME(issued_at_epoch_ms/1000) AS issued_jst, issued_by_staff_id AS issued_by,
       FROM_UNIXTIME(revoked_at_epoch_ms/1000) AS revoked_jst, active_slot FROM qr_credentials ORDER BY user_id, id;
SELECT 'qr_requests (punch results; no fingerprint)' AS section;
SELECT terminal_id, user_id, attendance_id, result_code, result_type, FROM_UNIXTIME(processed_at_epoch_ms/1000) AS processed_jst
FROM qr_requests ORDER BY processed_at_epoch_ms DESC LIMIT 20;
SELECT 'terminal guard' AS section;
SELECT terminal_id, guard_state, stop_reason, version FROM qr_terminal_guard;
SELECT 'operation_logs (latest 20; no details)' AS section;
SELECT id, FROM_UNIXTIME(operated_at_epoch_ms/1000) AS at_jst, actor_type, actor_id, operation_type, target_type, target_id, result, reason_code
FROM operation_logs ORDER BY id DESC LIMIT 20;
