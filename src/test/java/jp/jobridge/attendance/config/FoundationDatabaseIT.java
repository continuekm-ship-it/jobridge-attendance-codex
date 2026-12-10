package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;

/**
 * Independent database cases for IMP01-T08 through IMP01-T19.
 *
 * <p>Use the CASE_ID below as the stable key. Existing statement labels identify
 * individual checks within a case. T06 and T07 belong to the separate migration trial.
 * <pre>
 * IMP01-T08-fk-restrict  t08ForeignKeysAndRestrict
 * IMP01-T08-fk-definitions  t08AllForeignKeyDefinitions
 * IMP01-T08-missing-parents  t08AllMissingParents
 * IMP01-T09-users  t09_users
 * IMP01-T09-staff  t09_staff
 * IMP01-T09-terminals  t09_terminals
 * IMP01-T09-user-schedules  t09_user_schedules
 * IMP01-T09-daily-schedules  t09_daily_schedules
 * IMP01-T09-user-status-history  t09_user_status_history
 * IMP01-T09-attendance  t09_attendance
 * IMP01-T09-attendance-history  t09_attendance_history
 * IMP01-T09-qr-credentials  t09_qr_credentials
 * IMP01-T09-qr-requests  t09_qr_requests
 * IMP01-T09-qr-scan-state  t09_qr_scan_state
 * IMP01-T09-operation-logs  t09_operation_logs
 * IMP01-T09-settings  t09_settings
 * IMP01-T09-backup-history  t09_backup_history
 * IMP01-T10-boundaries  t10Boundaries
 * IMP01-T11  t11ActiveAttendanceUnique
 * IMP01-T12  t12RestoreConflict
 * IMP01-T13  t13ActiveQrUnique
 * IMP01-T14  t14CommitAcrossConnections
 * IMP01-T15  t15FullRollback
 * IMP01-T16  t16AtomicHistoryFullRollback
 * IMP01-T17  t17OptimisticLock
 * IMP01-T18  t18RowLockAndRegistration
 * IMP01-T19-lock-timeout  t19LockTimeout
 * IMP01-T19-deadlock  t19Deadlock
 * IMP01-T09-extra-master-schedule  t09AdditionalMasterAndScheduleCases
 * IMP01-T09-extra-attendance-history  t09AdditionalAttendanceAndHistoryCases
 * IMP01-T09-extra-qr-operation  t09AdditionalQrAndOperationCases
 * IMP01-T10-extra-boundaries  t10AdditionalBoundaries
 * </pre>
 *
 * <p>For a future approved execution, provision one opaque, non-secret RUN_ID
 * for all cases. The identifier is correlation data and grants no access.
 * Each record links CASE_ID, RUN_ID, and the method to the expected and observed
 * SQLState, vendor code, and constraint name. Record safe connection identifiers,
 * start/end timestamps, monotonic elapsed time, expected and observed row state
 * and counts, transaction outcome, retained synthetic rows, and verdict.
 * Use NOT_RUN for unexecuted cases and UNKNOWN for unavailable observations.
 * An unknown required constraint leaves the verdict pending. Correlate only
 * approved constraint names through a separately reviewed extraction path.
 * Keep raw exceptions, credentials, SQL values, and connection objects out of evidence.
 *
 * <p>Use unique synthetic fixtures. Roll back by default and record any committed
 * rows retained for review. Physical deletion is prohibited. Concurrency evidence
 * needs independent physical connections and measured wait behavior in addition
 * to latch arrival. The limits are lock wait 2 s, synchronization and SQL 5 s,
 * future 15 s, and test 30 s for the transaction cases. After verified full
 * rollback, at most one retry may be considered for an approved infrastructure
 * case. Authentication failures and unknown transaction outcomes are excluded.
 */
class FoundationDatabaseIT {
    private static final long NOW = 1764547200000L;
    private static final String DAY = "2026-01-15";
    private static final String JSON = "{\"schemaVersion\":1}";

    @BeforeEach
    void requireApprovedEnvironment() {
        // C-02A deliberately has no approved physical DB or DML permission.
        // A Maven profile, system property or environment variable cannot unlock this.
        throw new IllegalStateException("IMP01C_DB_TEST_NOT_APPROVED");
    }

    private static Connection openApprovedConnection() {
        // C must implement fixed-policy validation before obtaining any connection.
        // No DriverManager, DataSource, Spring context or credentials in C-02A.
        throw new IllegalStateException("IMP01C_CONNECTION_NOT_APPROVED");
    }

    @FunctionalInterface
    interface Work { void run(Connection c) throws SQLException; }

    private static void rollbackCase(Work work) throws SQLException {
        try (Connection c = openApprovedConnection()) {
            c.setAutoCommit(false);
            try { work.run(c); }
            finally { c.rollback(); }
        }
    }

    private static Map<String, Object> row(Object... pairs) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) values.put((String) pairs[i], pairs[i+1]);
        return values;
    }

    private static Map<String, Object> change(Map<String, Object> base, Object... pairs) {
        Map<String, Object> values = new LinkedHashMap<>(base);
        values.putAll(row(pairs));
        return values;
    }

    private static String token() {
        return UUID.randomUUID().toString().replace("-", "");
    }
    private static String hash() { return token() + token(); }

    private static long insert(Connection c, String table, Map<String, Object> values) throws SQLException {
        // Table and column identifiers come exclusively from fixed test literals.
        if (!table.matches("[a-z_]+") || values.keySet().stream().anyMatch(k -> !k.matches("[a-z_]+"))) {
            throw new IllegalArgumentException("Invalid test identifier");
        }
        String columns = String.join(",", values.keySet().stream().map(k -> "`" + k + "`").toList());
        String markers = String.join(",", Collections.nCopies(values.size(), "?"));
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO `" + table + "` (" + columns + ") VALUES (" + markers + ")", Statement.RETURN_GENERATED_KEYS)) {
            ps.setQueryTimeout(5);
            int i = 1;
            for (Object value : values.values()) ps.setObject(i++, value);
            assertEquals(1, ps.executeUpdate());
            try (ResultSet rs = ps.getGeneratedKeys()) { return rs.next() ? rs.getLong(1) : 0L; }
        }
    }

    private static int update(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setQueryTimeout(5);
            for (int i=0; i<params.length; i++) ps.setObject(i+1, params[i]);
            return ps.executeUpdate();
        }
    }
    private static long scalar(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setQueryTimeout(5);
            for (int i=0; i<params.length; i++) ps.setObject(i+1, params[i]);
            try (ResultSet rs=ps.executeQuery()) { assertTrue(rs.next()); return rs.getLong(1); }
        }
    }
    @FunctionalInterface interface SqlAction { void run() throws SQLException; }
    // Only fixed, approved DDL identifiers may be reported; never print driver messages or values.
    private static final List<String> CONSTRAINT_NAMES = List.of(
        "chk_users_status",
        "chk_users_period",
        "chk_users_version",
        "chk_staff_login_id",
        "chk_staff_role",
        "chk_staff_is_active",
        "chk_staff_must_change_password",
        "chk_staff_failed_login_count",
        "chk_staff_auth_version",
        "chk_staff_version",
        "uq_staff_login_id",
        "chk_terminals_token_hash",
        "chk_terminals_is_active",
        "chk_terminals_revoked_order",
        "chk_terminals_expiry",
        "chk_terminals_version",
        "uq_terminals_token_hash",
        "fk_terminals_registered_by_staff_id",
        "fk_terminals_revoked_by_staff_id",
        "chk_user_schedules_start_time",
        "chk_user_schedules_end_time",
        "chk_user_schedules_time_order",
        "chk_user_schedules_version",
        "uq_user_schedules_user_date",
        "fk_user_schedules_user_id",
        "fk_user_schedules_updated_by_staff_id",
        "chk_daily_schedules_start_time",
        "chk_daily_schedules_end_time",
        "chk_daily_schedules_time_order",
        "chk_daily_schedules_version",
        "uq_daily_schedules_user_date",
        "fk_daily_schedules_user_id",
        "fk_daily_schedules_updated_by_staff_id",
        "chk_user_status_history_status",
        "chk_user_status_history_period",
        "fk_user_status_history_user_id",
        "fk_user_status_history_recorded_by_staff_id",
        "chk_attendance_attendance_type",
        "chk_attendance_schedule_source",
        "chk_attendance_scheduled_start_time",
        "chk_attendance_scheduled_end_time",
        "chk_attendance_time_order",
        "chk_attendance_schedule_unset",
        "chk_attendance_actual_shape",
        "chk_attendance_start_method",
        "chk_attendance_end_method",
        "chk_attendance_remote_method",
        "chk_attendance_actual_order",
        "chk_attendance_is_deleted",
        "chk_attendance_delete_fields",
        "chk_attendance_version",
        "uq_attendance_active",
        "fk_attendance_user_id",
        "fk_attendance_created_by_staff_id",
        "fk_attendance_updated_by_staff_id",
        "fk_attendance_terminal_id",
        "fk_attendance_deleted_by_staff_id",
        "chk_attendance_history_operation_type",
        "chk_attendance_history_before_json",
        "chk_attendance_history_after_json",
        "chk_attendance_history_before_presence",
        "fk_attendance_history_attendance_id",
        "fk_attendance_history_staff_id",
        "chk_qr_credentials_token_hash",
        "chk_qr_credentials_revoked_order",
        "uq_qr_credentials_token_hash",
        "uq_qr_credentials_active",
        "fk_qr_credentials_user_id",
        "fk_qr_credentials_issued_by_staff_id",
        "fk_qr_credentials_revoked_by_staff_id",
        "chk_qr_requests_request_fingerprint",
        "chk_qr_requests_snapshot_json",
        "chk_qr_requests_result_type",
        "chk_qr_requests_result_shape",
        "fk_qr_requests_terminal_id",
        "fk_qr_requests_user_id",
        "fk_qr_requests_attendance_id",
        "fk_qr_scan_state_user_id",
        "chk_operation_logs_result",
        "chk_settings_version",
        "fk_settings_updated_by_staff_id",
        "chk_backup_history_execution_type",
        "chk_backup_history_result",
        "chk_backup_history_file_size",
        "chk_backup_history_file_hash",
        "fk_backup_history_executed_by_staff_id",
        "PRIMARY");

    private static String observedConstraint(SQLException ex) {
        String message = Objects.toString(ex.getMessage(), "");
        List<String> matches = CONSTRAINT_NAMES.stream().filter(name ->
            java.util.regex.Pattern.compile("(?<![A-Za-z0-9_])" +
                java.util.regex.Pattern.quote(name) + "(?![A-Za-z0-9_])")
                .matcher(message).find()).toList();
        return matches.size() == 1 ? matches.get(0) : "UNCONFIRMED";
    }

    private static boolean expectedState(int code, String state) {
        return switch (code) {
            case 4025, 1451, 1452, 1062, 1048 -> "23000".equals(state);
            case 1406 -> "22001".equals(state);
            // Strict ASCII conversion: candidate MariaDB classifications; verify in C.
            case 1366 -> "HY000".equals(state) || "22007".equals(state);
            default -> false;
        };
    }

    private static String safeState(SQLException ex) {
        String state = ex.getSQLState();
        return state != null && state.matches("[0-9A-Z]{5}") ? state : "UNCONFIRMED";
    }

    private static long countRows(Connection c, String table) throws SQLException {
        if (!table.matches("[a-z_]+")) throw new IllegalArgumentException("Invalid test identifier");
        return scalar(c, "SELECT COUNT(*) FROM `" + table + "`");
    }

    // Fixed approved column lists; exclusive synthetic test schema only. Never report row values.
    private static final Map<String,String> SNAPSHOT_SQL = Map.ofEntries(
        Map.entry("users", "SELECT `id`,`name`,`name_kana`,`enrollment_start_date`,`enrollment_end_date`,`status`,`version`,`created_at_epoch_ms`,`updated_at_epoch_ms` FROM `users` ORDER BY `id`"),
        Map.entry("staff", "SELECT `id`,`login_id`,`name`,`password_hash`,`role`,`is_active`,`must_change_password`,`failed_login_count`,`locked_until_epoch_ms`,`auth_version`,`version`,`created_at_epoch_ms`,`updated_at_epoch_ms` FROM `staff` ORDER BY `id`"),
        Map.entry("terminals", "SELECT `id`,`terminal_name`,`token_hash`,`is_active`,`issued_at_epoch_ms`,`expires_at_epoch_ms`,`registered_by_staff_id`,`revoked_at_epoch_ms`,`revoked_by_staff_id`,`version` FROM `terminals` ORDER BY `id`"),
        Map.entry("user_schedules", "SELECT `id`,`user_id`,`effective_from_date`,`start_time`,`end_time`,`updated_by_staff_id`,`version`,`created_at_epoch_ms`,`updated_at_epoch_ms` FROM `user_schedules` ORDER BY `id`"),
        Map.entry("daily_schedules", "SELECT `id`,`user_id`,`schedule_date`,`start_time`,`end_time`,`updated_by_staff_id`,`version`,`created_at_epoch_ms`,`updated_at_epoch_ms` FROM `daily_schedules` ORDER BY `id`"),
        Map.entry("user_status_history", "SELECT `id`,`user_id`,`effective_from_date`,`status`,`enrollment_start_date`,`enrollment_end_date`,`recorded_by_staff_id`,`recorded_at_epoch_ms` FROM `user_status_history` ORDER BY `id`"),
        Map.entry("attendance", "SELECT `id`,`user_id`,`attendance_date`,`attendance_type`,`scheduled_start_time`,`scheduled_end_time`,`schedule_source`,`actual_start_at_epoch_s`,`actual_end_at_epoch_s`,`contact_status`,`start_method`,`end_method`,`note`,`created_by_staff_id`,`updated_by_staff_id`,`terminal_id`,`is_deleted`,`deleted_at_epoch_ms`,`deleted_by_staff_id`,`version`,`created_at_epoch_ms`,`updated_at_epoch_ms`,`active_slot` FROM `attendance` ORDER BY `id`"),
        Map.entry("attendance_history", "SELECT `id`,`attendance_id`,`operation_type`,`before_data`,`after_data`,`staff_id`,`reason`,`operated_at_epoch_ms` FROM `attendance_history` ORDER BY `id`"),
        Map.entry("qr_credentials", "SELECT `id`,`user_id`,`token_hash`,`issued_at_epoch_ms`,`issued_by_staff_id`,`revoked_at_epoch_ms`,`revoked_by_staff_id`,`active_slot` FROM `qr_credentials` ORDER BY `id`"),
        Map.entry("qr_requests", "SELECT `request_id`,`terminal_id`,`request_fingerprint`,`user_id`,`attendance_id`,`result_code`,`result_type`,`actual_at_epoch_s`,`processed_at_epoch_ms`,`result_snapshot` FROM `qr_requests` ORDER BY `request_id`"),
        Map.entry("qr_scan_state", "SELECT `user_id`,`last_success_at_epoch_ms` FROM `qr_scan_state` ORDER BY `user_id`"),
        Map.entry("operation_logs", "SELECT `id`,`operated_at_epoch_ms`,`actor_type`,`actor_id`,`operation_type`,`target_type`,`target_id`,`result`,`reason_code`,`source_address`,`details` FROM `operation_logs` ORDER BY `id`"),
        Map.entry("settings", "SELECT `key`,`value`,`updated_by_staff_id`,`version`,`updated_at_epoch_ms` FROM `settings` ORDER BY `key`"),
        Map.entry("backup_history", "SELECT `id`,`execution_type`,`executed_by_staff_id`,`started_at_epoch_ms`,`finished_at_epoch_ms`,`file_name`,`file_size`,`file_hash`,`result`,`integrity_result`,`error_code` FROM `backup_history` ORDER BY `id`"));
    private static String state(Connection c,String table) throws SQLException {
        String sql=SNAPSHOT_SQL.get(table);
        if(sql==null) throw new IllegalArgumentException("SNAPSHOT_TABLE_NOT_ALLOWED");
        try {
            var digest=java.security.MessageDigest.getInstance("SHA-256");
            try (PreparedStatement ps=c.prepareStatement(sql)) {
                ps.setQueryTimeout(5);
                try(ResultSet rs=ps.executeQuery()) {
                    int n=rs.getMetaData().getColumnCount();
                    while(rs.next()) {
                        digest.update((byte)1);
                        for(int i=1;i<=n;i++) {
                            String value=rs.getString(i);
                            if(value==null) { digest.update((byte)0); continue; }
                            byte[] bytes=value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                            digest.update((byte)1);
                            digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());
                            digest.update(bytes);
                        }
                    }
                }
            }
            return java.util.HexFormat.of().formatHex(digest.digest());
        } catch(java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException("SNAPSHOT_HASH_UNAVAILABLE"); }
    }

    // Table counts assume the separately approved exclusive test schema and session policy in C.
    // Check before savepoint rollback too: rollback alone must not hide unexpected row changes.
    private static void rejectEvidence(Connection c, String label, String table,
            String expectedConstraint, SqlAction action, int... codes) throws SQLException {
        long before = countRows(c, table);
        String beforeState = state(c, table);
        Savepoint sp = c.setSavepoint();
        try {
            SQLException ex;
            try {
                action.run();
                throw new AssertionError("Unexpected acceptance: " + label);
            } catch (SQLException failure) {
                ex = failure;
            }
            String state = safeState(ex);
            String observed = observedConstraint(ex);
            long after = countRows(c, table);
            System.out.printf("CASE=%s TABLE=%s CODE=%d SQLSTATE=%s EXPECTED_CONSTRAINT=%s OBSERVED_CONSTRAINT=%s ROWS_BEFORE=%d ROWS_AFTER_REJECT=%d%n",
                    label, table, ex.getErrorCode(), state, expectedConstraint, observed, before, after);
            assertTrue(Arrays.stream(codes).anyMatch(code -> code == ex.getErrorCode()), "Unexpected vendor code: " + label);
            assertTrue(expectedState(ex.getErrorCode(), state), "Unexpected SQLState: " + label);
            if (!"N/A".equals(expectedConstraint) && !"UNSPECIFIED".equals(expectedConstraint)) {
                assertEquals(expectedConstraint, observed, "Constraint evidence mismatch: " + label);
            }
            assertEquals(before, after, "Rejected statement changed row count: " + label);
            assertEquals(beforeState, state(c, table), "Rejected row state changed: " + label);
            System.out.printf("CASE=%s ROW_STATE_AFTER_REJECT=UNCHANGED%n", label);
        } finally {
            c.rollback(sp);
            c.releaseSavepoint(sp);
            long restored = countRows(c, table);
            System.out.printf("CASE=%s ROWS_AFTER_SAVEPOINT_ROLLBACK=%d%n", label, restored);
            assertEquals(before, restored, "Savepoint row count mismatch: " + label);
            assertEquals(beforeState, state(c, table), "Savepoint row state changed: " + label);
        }
    }

    private static void invalidNamed(Connection c, String label, String table,
            Map<String,Object> values, String expectedConstraint, int... codes) throws SQLException {
        rejectEvidence(c, label, table, expectedConstraint, () -> insert(c, table, values), codes);
    }

    private static void valid(Connection c, String table, Map<String,Object> values) throws SQLException {
        String label=StackWalker.getInstance().walk(frames->frames.skip(1).findFirst().map(f->f.getMethodName()+"_L"+f.getLineNumber()+"_"+table).orElseThrow());
        long before = countRows(c, table);
        String beforeState = state(c, table);
        Savepoint sp = c.setSavepoint();
        try {
            insert(c, table, values);
            long after = countRows(c, table);
            System.out.printf("CASE=%s ROWS_BEFORE=%d ROWS_AFTER_INSERT=%d%n", label, before, after);
            assertEquals(before + 1, after);
        } finally {
            c.rollback(sp);
            c.releaseSavepoint(sp);
            assertEquals(before, countRows(c, table));
            assertEquals(beforeState, state(c, table), "Valid case rollback row state");
        }
    }
    private static Map<String,Object> user() { return row("name", "Synthetic " + token(), "enrollment_start_date", DAY, "status", "ACTIVE", "created_at_epoch_ms", NOW, "updated_at_epoch_ms", NOW); }
    private static Map<String,Object> staff() { return row("login_id", "it-" + token(), "name", "Synthetic", "password_hash", "not-a-real-credential", "role", "STAFF", "is_active", 1, "created_at_epoch_ms", NOW, "updated_at_epoch_ms", NOW); }
    private static Map<String,Object> attendance(long u) { return row("user_id", u, "attendance_date", DAY, "attendance_type", "ONSITE", "schedule_source", "UNSET", "actual_start_at_epoch_s", NOW/1000, "start_method", "MANUAL", "created_at_epoch_ms", NOW, "updated_at_epoch_ms", NOW); }
    private static Map<String,Object> qr(long u, long s) { return row("user_id", u, "token_hash", hash(), "issued_at_epoch_ms", NOW, "issued_by_staff_id", s); }
    private static Map<String,Object> terminal(long s) { return row("terminal_name", "Synthetic", "token_hash", hash(), "is_active", 1, "issued_at_epoch_ms", NOW, "expires_at_epoch_ms", NOW+1000, "registered_by_staff_id", s); }
    private static Map<String,Object> history(long a,long s) { return row("attendance_id",a,"operation_type","CREATE","after_data",JSON,"staff_id",s,"operated_at_epoch_ms",NOW); }

    @Test void t08ForeignKeysAndRestrict() throws SQLException {
        rollbackCase(c -> {
            long u=insert(c,"users",user());
            long s=insert(c,"staff",staff());
            long a=insert(c,"attendance",attendance(u));
            assertEquals(0L, scalar(c,"SELECT COUNT(*) FROM users WHERE id=-1"));
            invalidNamed(c,"t08ForeignKeysAndRestrict_01","attendance",attendance(-1),"fk_attendance_user_id",1452);
            rejectEvidence(c, "T08_PARENT_RESTRICT", "users", "fk_attendance_user_id", () -> update(c,"UPDATE users SET id=-1 WHERE id=?",u),1451);
            assertEquals(u,scalar(c,"SELECT user_id FROM attendance WHERE id=?",a));
            assertEquals(1L,scalar(c,"SELECT COUNT(*) FROM staff WHERE id=?",s));
        });
    }

    @Test void t08AllForeignKeyDefinitions() throws SQLException {
        rollbackCase(c -> {
            Set<String> expected=Set.of(
                "terminals|fk_terminals_registered_by_staff_id|registered_by_staff_id|staff|id|RESTRICT|RESTRICT",
                "terminals|fk_terminals_revoked_by_staff_id|revoked_by_staff_id|staff|id|RESTRICT|RESTRICT",
                "user_schedules|fk_user_schedules_user_id|user_id|users|id|RESTRICT|RESTRICT",
                "user_schedules|fk_user_schedules_updated_by_staff_id|updated_by_staff_id|staff|id|RESTRICT|RESTRICT",
                "daily_schedules|fk_daily_schedules_user_id|user_id|users|id|RESTRICT|RESTRICT",
                "daily_schedules|fk_daily_schedules_updated_by_staff_id|updated_by_staff_id|staff|id|RESTRICT|RESTRICT",
                "user_status_history|fk_user_status_history_user_id|user_id|users|id|RESTRICT|RESTRICT",
                "user_status_history|fk_user_status_history_recorded_by_staff_id|recorded_by_staff_id|staff|id|RESTRICT|RESTRICT",
                "attendance|fk_attendance_user_id|user_id|users|id|RESTRICT|RESTRICT",
                "attendance|fk_attendance_created_by_staff_id|created_by_staff_id|staff|id|RESTRICT|RESTRICT",
                "attendance|fk_attendance_updated_by_staff_id|updated_by_staff_id|staff|id|RESTRICT|RESTRICT",
                "attendance|fk_attendance_terminal_id|terminal_id|terminals|id|RESTRICT|RESTRICT",
                "attendance|fk_attendance_deleted_by_staff_id|deleted_by_staff_id|staff|id|RESTRICT|RESTRICT",
                "attendance_history|fk_attendance_history_attendance_id|attendance_id|attendance|id|RESTRICT|RESTRICT",
                "attendance_history|fk_attendance_history_staff_id|staff_id|staff|id|RESTRICT|RESTRICT",
                "qr_credentials|fk_qr_credentials_user_id|user_id|users|id|RESTRICT|RESTRICT",
                "qr_credentials|fk_qr_credentials_issued_by_staff_id|issued_by_staff_id|staff|id|RESTRICT|RESTRICT",
                "qr_credentials|fk_qr_credentials_revoked_by_staff_id|revoked_by_staff_id|staff|id|RESTRICT|RESTRICT",
                "qr_requests|fk_qr_requests_terminal_id|terminal_id|terminals|id|RESTRICT|RESTRICT",
                "qr_requests|fk_qr_requests_user_id|user_id|users|id|RESTRICT|RESTRICT",
                "qr_requests|fk_qr_requests_attendance_id|attendance_id|attendance|id|RESTRICT|RESTRICT",
                "qr_scan_state|fk_qr_scan_state_user_id|user_id|users|id|RESTRICT|RESTRICT",
                "settings|fk_settings_updated_by_staff_id|updated_by_staff_id|staff|id|RESTRICT|RESTRICT",
                "backup_history|fk_backup_history_executed_by_staff_id|executed_by_staff_id|staff|id|RESTRICT|RESTRICT");
            Set<String> actual=new HashSet<>();
            String sql="SELECT k.TABLE_NAME,k.CONSTRAINT_NAME,k.COLUMN_NAME,k.REFERENCED_TABLE_NAME,k.REFERENCED_COLUMN_NAME,r.DELETE_RULE,r.UPDATE_RULE "
                +"FROM information_schema.KEY_COLUMN_USAGE k JOIN information_schema.REFERENTIAL_CONSTRAINTS r "
                +"ON k.CONSTRAINT_SCHEMA=r.CONSTRAINT_SCHEMA AND k.TABLE_NAME=r.TABLE_NAME AND k.CONSTRAINT_NAME=r.CONSTRAINT_NAME "
                +"WHERE k.CONSTRAINT_SCHEMA=DATABASE() AND k.REFERENCED_TABLE_NAME IS NOT NULL AND k.REFERENCED_TABLE_SCHEMA=DATABASE()";
            try(PreparedStatement ps=c.prepareStatement(sql)) {
                ps.setQueryTimeout(5);
                try(ResultSet rs=ps.executeQuery()) {
                    while(rs.next()) {
                        List<String> fields=new ArrayList<>();
                        for(int i=1;i<=7;i++) fields.add(rs.getString(i));
                        assertTrue(actual.add(String.join("|",fields)),"Duplicate FK metadata");
                    }
                }
            }
            assertEquals(expected,actual,"All approved FK definitions");
            System.out.printf("CASE=T08_FK_METADATA MATCH=%d/%d%n",actual.size(),expected.size());
        });
    }
    @Test void t08AllMissingParents() throws SQLException {
        rollbackCase(c -> {
            long u=insert(c,"users",user()), st=insert(c,"staff",staff());
            long t=insert(c,"terminals",terminal(st)), a=insert(c,"attendance",attendance(u));
            for(String table:List.of("users","staff","terminals","attendance"))
                assertEquals(0L,scalar(c,"SELECT COUNT(*) FROM `"+table+"` WHERE id=-1"));
            Map<String,Map<String,Object>> fixtures=Map.ofEntries(
                Map.entry("terminals",change(terminal(st),"revoked_at_epoch_ms",NOW,"revoked_by_staff_id",st)),
                Map.entry("user_schedules",row("user_id",u,"effective_from_date",DAY,"updated_by_staff_id",st,"created_at_epoch_ms",NOW,"updated_at_epoch_ms",NOW)),
                Map.entry("daily_schedules",row("user_id",u,"schedule_date",DAY,"updated_by_staff_id",st,"created_at_epoch_ms",NOW,"updated_at_epoch_ms",NOW)),
                Map.entry("user_status_history",row("user_id",u,"effective_from_date",DAY,"status","ACTIVE","enrollment_start_date",DAY,"recorded_by_staff_id",st,"recorded_at_epoch_ms",NOW)),
                Map.entry("attendance",change(attendance(u),"attendance_date","2026-01-16","created_by_staff_id",st,"updated_by_staff_id",st,"terminal_id",t,"is_deleted",1,"deleted_at_epoch_ms",NOW,"deleted_by_staff_id",st)),
                Map.entry("attendance_history",history(a,st)),
                Map.entry("qr_credentials",change(qr(u,st),"revoked_at_epoch_ms",NOW,"revoked_by_staff_id",st)),
                Map.entry("qr_requests",row("request_id",token(),"terminal_id",t,"request_fingerprint",hash(),"result_code","SYNTHETIC","processed_at_epoch_ms",NOW,"result_type","CHECK_IN","user_id",u,"attendance_id",a,"actual_at_epoch_s",NOW/1000,"result_snapshot",JSON)),
                Map.entry("qr_scan_state",row("user_id",u,"last_success_at_epoch_ms",NOW)),
                Map.entry("settings",row("key","it-"+token(),"value","synthetic","updated_by_staff_id",st,"updated_at_epoch_ms",NOW)),
                Map.entry("backup_history",row("execution_type","AUTO","started_at_epoch_ms",NOW,"result","RUNNING","executed_by_staff_id",st)));
            invalidNamed(c,"T08_fk_terminals_registered_by_staff_id","terminals",change(fixtures.get("terminals"),"registered_by_staff_id",-1L),"fk_terminals_registered_by_staff_id",1452);
            invalidNamed(c,"T08_fk_terminals_revoked_by_staff_id","terminals",change(fixtures.get("terminals"),"revoked_by_staff_id",-1L),"fk_terminals_revoked_by_staff_id",1452);
            invalidNamed(c,"T08_fk_user_schedules_user_id","user_schedules",change(fixtures.get("user_schedules"),"user_id",-1L),"fk_user_schedules_user_id",1452);
            invalidNamed(c,"T08_fk_user_schedules_updated_by_staff_id","user_schedules",change(fixtures.get("user_schedules"),"updated_by_staff_id",-1L),"fk_user_schedules_updated_by_staff_id",1452);
            invalidNamed(c,"T08_fk_daily_schedules_user_id","daily_schedules",change(fixtures.get("daily_schedules"),"user_id",-1L),"fk_daily_schedules_user_id",1452);
            invalidNamed(c,"T08_fk_daily_schedules_updated_by_staff_id","daily_schedules",change(fixtures.get("daily_schedules"),"updated_by_staff_id",-1L),"fk_daily_schedules_updated_by_staff_id",1452);
            invalidNamed(c,"T08_fk_user_status_history_user_id","user_status_history",change(fixtures.get("user_status_history"),"user_id",-1L),"fk_user_status_history_user_id",1452);
            invalidNamed(c,"T08_fk_user_status_history_recorded_by_staff_id","user_status_history",change(fixtures.get("user_status_history"),"recorded_by_staff_id",-1L),"fk_user_status_history_recorded_by_staff_id",1452);
            invalidNamed(c,"T08_fk_attendance_user_id","attendance",change(fixtures.get("attendance"),"user_id",-1L),"fk_attendance_user_id",1452);
            invalidNamed(c,"T08_fk_attendance_created_by_staff_id","attendance",change(fixtures.get("attendance"),"created_by_staff_id",-1L),"fk_attendance_created_by_staff_id",1452);
            invalidNamed(c,"T08_fk_attendance_updated_by_staff_id","attendance",change(fixtures.get("attendance"),"updated_by_staff_id",-1L),"fk_attendance_updated_by_staff_id",1452);
            invalidNamed(c,"T08_fk_attendance_terminal_id","attendance",change(fixtures.get("attendance"),"terminal_id",-1L),"fk_attendance_terminal_id",1452);
            invalidNamed(c,"T08_fk_attendance_deleted_by_staff_id","attendance",change(fixtures.get("attendance"),"deleted_by_staff_id",-1L),"fk_attendance_deleted_by_staff_id",1452);
            invalidNamed(c,"T08_fk_attendance_history_attendance_id","attendance_history",change(fixtures.get("attendance_history"),"attendance_id",-1L),"fk_attendance_history_attendance_id",1452);
            invalidNamed(c,"T08_fk_attendance_history_staff_id","attendance_history",change(fixtures.get("attendance_history"),"staff_id",-1L),"fk_attendance_history_staff_id",1452);
            invalidNamed(c,"T08_fk_qr_credentials_user_id","qr_credentials",change(fixtures.get("qr_credentials"),"user_id",-1L),"fk_qr_credentials_user_id",1452);
            invalidNamed(c,"T08_fk_qr_credentials_issued_by_staff_id","qr_credentials",change(fixtures.get("qr_credentials"),"issued_by_staff_id",-1L),"fk_qr_credentials_issued_by_staff_id",1452);
            invalidNamed(c,"T08_fk_qr_credentials_revoked_by_staff_id","qr_credentials",change(fixtures.get("qr_credentials"),"revoked_by_staff_id",-1L),"fk_qr_credentials_revoked_by_staff_id",1452);
            invalidNamed(c,"T08_fk_qr_requests_terminal_id","qr_requests",change(fixtures.get("qr_requests"),"terminal_id",-1L),"fk_qr_requests_terminal_id",1452);
            invalidNamed(c,"T08_fk_qr_requests_user_id","qr_requests",change(fixtures.get("qr_requests"),"user_id",-1L),"fk_qr_requests_user_id",1452);
            invalidNamed(c,"T08_fk_qr_requests_attendance_id","qr_requests",change(fixtures.get("qr_requests"),"attendance_id",-1L),"fk_qr_requests_attendance_id",1452);
            invalidNamed(c,"T08_fk_qr_scan_state_user_id","qr_scan_state",change(fixtures.get("qr_scan_state"),"user_id",-1L),"fk_qr_scan_state_user_id",1452);
            invalidNamed(c,"T08_fk_settings_updated_by_staff_id","settings",change(fixtures.get("settings"),"updated_by_staff_id",-1L),"fk_settings_updated_by_staff_id",1452);
            invalidNamed(c,"T08_fk_backup_history_executed_by_staff_id","backup_history",change(fixtures.get("backup_history"),"executed_by_staff_id",-1L),"fk_backup_history_executed_by_staff_id",1452);
        });
    }

    @Test void t09_users() throws SQLException {
        rollbackCase(c -> {
            Map<String,Object> b=user();
            valid(c,"users",b);
            valid(c,"users",change(b,"status","SUSPENDED"));
            valid(c,"users",change(b,"status","GRADUATED"));
            valid(c,"users",change(b,"status","ENDED"));
            valid(c,"users",change(b,"enrollment_end_date","2026-01-15"));
            invalidNamed(c,"t09_users_01","users",change(b,"status","UNKNOWN"),"chk_users_status",4025);
            invalidNamed(c,"t09_users_02","users",change(b,"enrollment_end_date","2026-01-14"),"chk_users_period",4025);
            invalidNamed(c,"t09_users_03","users",change(b,"version",0),"chk_users_version",4025);
        });
    }

    @Test void t09_staff() throws SQLException {
        rollbackCase(c -> {
            Map<String,Object> b=staff();
            valid(c,"staff",b);
            valid(c,"staff",change(b,"role","ADMIN"));
            valid(c,"staff",change(b,"is_active",0));
            valid(c,"staff",change(b,"must_change_password",0));
            invalidNamed(c,"t09_staff_01","staff",change(b,"role","UNKNOWN"),"chk_staff_role",4025);
            invalidNamed(c,"t09_staff_02","staff",change(b,"is_active",2),"chk_staff_is_active",4025);
            invalidNamed(c,"t09_staff_03","staff",change(b,"must_change_password",2),"chk_staff_must_change_password",4025);
            invalidNamed(c,"t09_staff_04","staff",change(b,"failed_login_count",-1),"chk_staff_failed_login_count",4025);
            invalidNamed(c,"t09_staff_05","staff",change(b,"version",0),"chk_staff_version",4025);
            invalidNamed(c,"t09_staff_06","staff",change(b,"auth_version",0),"chk_staff_auth_version",4025);
            invalidNamed(c,"t09_staff_07","staff",change(b,"login_id","UPPER"),"chk_staff_login_id",4025);
            insert(c,"staff",b);
            invalidNamed(c,"t09_staff_08","staff",b,"uq_staff_login_id",1062);
        });
    }

    @Test void t09_terminals() throws SQLException {
        rollbackCase(c -> {
            long u=insert(c,"users",user());
            long s=insert(c,"staff",staff());
            Map<String,Object> b=terminal(s);
            valid(c,"terminals",b);
            invalidNamed(c,"t09_terminals_01","terminals",change(b,"expires_at_epoch_ms",NOW),"chk_terminals_expiry",4025);
            invalidNamed(c,"t09_terminals_02","terminals",change(b,"revoked_at_epoch_ms",NOW-1),"chk_terminals_revoked_order",4025);
            invalidNamed(c,"t09_terminals_03","terminals",change(b,"token_hash","bad"),"chk_terminals_token_hash",4025);
            invalidNamed(c,"t09_terminals_04","terminals",change(b,"is_active",2),"chk_terminals_is_active",4025);
            invalidNamed(c,"t09_terminals_05","terminals",change(b,"version",0),"chk_terminals_version",4025);
            insert(c,"terminals",b);
            invalidNamed(c,"t09_terminals_06","terminals",b,"uq_terminals_token_hash",1062);
        });
    }

    @Test void t09_user_schedules() throws SQLException {
        rollbackCase(c -> {
            long u=insert(c,"users",user());
            long s=insert(c,"staff",staff());
            Map<String,Object> b=row("user_id",u,"effective_from_date",DAY,"updated_by_staff_id",s,"created_at_epoch_ms",NOW,"updated_at_epoch_ms",NOW);
            valid(c,"user_schedules",b);
            valid(c,"user_schedules",change(b,"start_time","00:00:00"));
            valid(c,"user_schedules",change(b,"end_time","23:59:00"));
            valid(c,"user_schedules",change(b,"start_time","12:00:00","end_time","12:00:00"));
            invalidNamed(c,"t09_user_schedules_01","user_schedules",change(b,"start_time","-01:00:00"),"chk_user_schedules_start_time",4025);
            invalidNamed(c,"t09_user_schedules_02","user_schedules",change(b,"start_time","24:00:00"),"chk_user_schedules_start_time",4025);
            invalidNamed(c,"t09_user_schedules_03","user_schedules",change(b,"start_time","12:00:01"),"chk_user_schedules_start_time",4025);
            invalidNamed(c,"t09_user_schedules_04","user_schedules",change(b,"version",0),"chk_user_schedules_version",4025);
            invalidNamed(c,"t09_user_schedules_05","user_schedules",change(b,"start_time","12:00:00","end_time","11:00:00"),"chk_user_schedules_time_order",4025);
            insert(c,"user_schedules",b);
            invalidNamed(c,"t09_user_schedules_06","user_schedules",b,"uq_user_schedules_user_date",1062);
        });
    }

    @Test void t09_daily_schedules() throws SQLException {
        rollbackCase(c -> {
            long u=insert(c,"users",user());
            long s=insert(c,"staff",staff());
            Map<String,Object> b=row("user_id",u,"schedule_date",DAY,"updated_by_staff_id",s,"created_at_epoch_ms",NOW,"updated_at_epoch_ms",NOW);
            valid(c,"daily_schedules",b);
            valid(c,"daily_schedules",change(b,"start_time","00:00:00"));
            valid(c,"daily_schedules",change(b,"end_time","23:59:00"));
            invalidNamed(c,"t09_daily_schedules_01","daily_schedules",change(b,"start_time","-01:00:00"),"chk_daily_schedules_start_time",4025);
            invalidNamed(c,"t09_daily_schedules_02","daily_schedules",change(b,"end_time","24:00:00"),"chk_daily_schedules_end_time",4025);
            invalidNamed(c,"t09_daily_schedules_03","daily_schedules",change(b,"end_time","12:00:01"),"chk_daily_schedules_end_time",4025);
            invalidNamed(c,"t09_daily_schedules_04","daily_schedules",change(b,"version",0),"chk_daily_schedules_version",4025);
            invalidNamed(c,"t09_daily_schedules_05","daily_schedules",change(b,"start_time","12:00:00","end_time","11:00:00"),"chk_daily_schedules_time_order",4025);
            insert(c,"daily_schedules",b);
            invalidNamed(c,"t09_daily_schedules_06","daily_schedules",b,"uq_daily_schedules_user_date",1062);
        });
    }

    @Test void t09_user_status_history() throws SQLException {
        rollbackCase(c -> {
            long u=insert(c,"users",user());
            long s=insert(c,"staff",staff());
            Map<String,Object> b=row("user_id",u,"effective_from_date",DAY,"status","ACTIVE","enrollment_start_date",DAY,"recorded_by_staff_id",s,"recorded_at_epoch_ms",NOW);
            valid(c,"user_status_history",b);
            valid(c,"user_status_history",change(b,"status","SUSPENDED"));
            valid(c,"user_status_history",change(b,"status","GRADUATED"));
            valid(c,"user_status_history",change(b,"status","ENDED"));
            valid(c,"user_status_history",change(b,"enrollment_end_date",DAY));
            invalidNamed(c,"t09_user_status_history_01","user_status_history",change(b,"status","UNKNOWN"),"chk_user_status_history_status",4025);
            invalidNamed(c,"t09_user_status_history_02","user_status_history",change(b,"enrollment_end_date","2026-01-14"),"chk_user_status_history_period",4025);
        });
    }

    @Test void t09_attendance() throws SQLException {
        rollbackCase(c -> {
            long u=insert(c,"users",user());
            long s=insert(c,"staff",staff());
            Map<String,Object> b=attendance(u);
            valid(c,"attendance",b);
            valid(c,"attendance",change(b,"attendance_type","REMOTE"));
            valid(c,"attendance",change(b,"attendance_type","ABSENT","actual_start_at_epoch_s",null,"start_method",null));
            valid(c,"attendance",change(b,"actual_end_at_epoch_s",NOW/1000,"end_method","MANUAL"));
            valid(c,"attendance",change(b,"schedule_source","BASE","scheduled_start_time","12:00:00"));
            invalidNamed(c,"t09_attendance_01","attendance",change(b,"attendance_type","UNKNOWN"),"UNSPECIFIED",4025);
            invalidNamed(c,"t09_attendance_02","attendance",change(b,"attendance_type","ABSENT"),"chk_attendance_actual_shape",4025);
            invalidNamed(c,"t09_attendance_03","attendance",change(b,"actual_start_at_epoch_s",null),"chk_attendance_actual_shape",4025);
            invalidNamed(c,"t09_attendance_04","attendance",change(b,"actual_end_at_epoch_s",NOW/1000+1),"chk_attendance_actual_shape",4025);
            invalidNamed(c,"t09_attendance_05","attendance",change(b,"start_method","BAD"),"chk_attendance_start_method",4025);
            invalidNamed(c,"t09_attendance_06","attendance",change(b,"attendance_type","REMOTE","start_method","QR"),"chk_attendance_remote_method",4025);
            invalidNamed(c,"t09_attendance_07","attendance",change(b,"actual_end_at_epoch_s",NOW/1000-1,"end_method","MANUAL"),"chk_attendance_actual_order",4025);
            invalidNamed(c,"t09_attendance_08","attendance",change(b,"scheduled_start_time","12:00:00"),"chk_attendance_schedule_unset",4025);
            invalidNamed(c,"t09_attendance_09","attendance",change(b,"is_deleted",1),"chk_attendance_delete_fields",4025);
            invalidNamed(c,"t09_attendance_10","attendance",change(b,"version",0),"chk_attendance_version",4025);
        });
    }

    @Test void t09_attendance_history() throws SQLException {
        rollbackCase(c -> {
            long u=insert(c,"users",user());
            long s=insert(c,"staff",staff());
            long a=insert(c,"attendance",attendance(u));
            Map<String,Object> b=history(a,s);
            valid(c,"attendance_history",b);
            valid(c,"attendance_history",change(b,"operation_type","CORRECT","before_data",JSON));
            valid(c,"attendance_history",change(b,"operation_type","DELETE","before_data",JSON));
            valid(c,"attendance_history",change(b,"operation_type","RESTORE","before_data",JSON));
            invalidNamed(c,"t09_attendance_history_01","attendance_history",change(b,"operation_type","BAD"),"UNSPECIFIED",4025);
            invalidNamed(c,"t09_attendance_history_02","attendance_history",change(b,"operation_type","CORRECT"),"chk_attendance_history_before_presence",4025);
            invalidNamed(c,"t09_attendance_history_03","attendance_history",change(b,"after_data","{"),"chk_attendance_history_after_json",4025);
            invalidNamed(c,"t09_attendance_history_04","attendance_history",change(b,"before_data","{","operation_type","CORRECT"),"chk_attendance_history_before_json",4025);
        });
    }

    @Test void t09_qr_credentials() throws SQLException {
        rollbackCase(c -> {
            long u=insert(c,"users",user());
            long s=insert(c,"staff",staff());
            Map<String,Object> b=qr(u,s);
            valid(c,"qr_credentials",b);
            valid(c,"qr_credentials",change(b,"revoked_at_epoch_ms",NOW,"revoked_by_staff_id",s));
            invalidNamed(c,"t09_qr_credentials_01","qr_credentials",change(b,"token_hash","bad"),"chk_qr_credentials_token_hash",4025);
            invalidNamed(c,"t09_qr_credentials_02","qr_credentials",change(b,"revoked_at_epoch_ms",NOW-1),"chk_qr_credentials_revoked_order",4025);
            insert(c,"qr_credentials",b);
            invalidNamed(c,"T09_QR_TOKEN_DUPLICATE","qr_credentials",change(b,"revoked_at_epoch_ms",NOW),"uq_qr_credentials_token_hash",1062);
        });
    }

    @Test void t09_qr_requests() throws SQLException {
        rollbackCase(c -> {
            long u=insert(c,"users",user());
            long s=insert(c,"staff",staff());
            long a=insert(c,"attendance",attendance(u));
            long t=insert(c,"terminals",terminal(s));
            Map<String,Object> b=row("request_id",token(),"terminal_id",t,"request_fingerprint",hash(),"result_code","SYNTHETIC","processed_at_epoch_ms",NOW);
            valid(c,"qr_requests",b);
            valid(c,"qr_requests",change(b,"result_type","CHECK_IN","user_id",u,"attendance_id",a,"actual_at_epoch_s",NOW/1000,"result_snapshot",JSON));
            invalidNamed(c,"t09_qr_requests_01","qr_requests",change(b,"request_fingerprint","bad"),"chk_qr_requests_request_fingerprint",4025);
            invalidNamed(c,"t09_qr_requests_02","qr_requests",change(b,"result_snapshot","{"),"chk_qr_requests_snapshot_json",4025);
            invalidNamed(c,"t09_qr_requests_03","qr_requests",change(b,"result_type","BAD"),"UNSPECIFIED",4025);
            invalidNamed(c,"t09_qr_requests_04","qr_requests",change(b,"result_type","CHECK_IN"),"chk_qr_requests_result_shape",4025);
            invalidNamed(c,"t09_qr_requests_05","qr_requests",change(b,"actual_at_epoch_s",NOW/1000),"chk_qr_requests_result_shape",4025);
            insert(c,"qr_requests",b);
            invalidNamed(c,"t09_qr_requests_06","qr_requests",b,"PRIMARY",1062);
        });
    }

    @Test void t09_qr_scan_state() throws SQLException {
        rollbackCase(c -> {
            long u=insert(c,"users",user());
            long s=insert(c,"staff",staff());
            Map<String,Object> b=row("user_id",u,"last_success_at_epoch_ms",NOW);
            valid(c,"qr_scan_state",b);
            invalidNamed(c,"t09_qr_scan_state_01","qr_scan_state",change(b,"user_id",-1),"fk_qr_scan_state_user_id",1452);
            insert(c,"qr_scan_state",b);
            invalidNamed(c,"t09_qr_scan_state_02","qr_scan_state",b,"PRIMARY",1062);
        });
    }

    @Test void t09_operation_logs() throws SQLException {
        rollbackCase(c -> {
            Map<String,Object> b=row("operated_at_epoch_ms",NOW,"actor_type","SYSTEM","operation_type","SYNTHETIC","result","SUCCESS");
            valid(c,"operation_logs",b);
            valid(c,"operation_logs",change(b,"result","FAILURE"));
            invalidNamed(c,"t09_operation_logs_01","operation_logs",change(b,"result","BAD"),"chk_operation_logs_result",4025);
        });
    }

    @Test void t09_settings() throws SQLException {
        rollbackCase(c -> {
            long u=insert(c,"users",user());
            long s=insert(c,"staff",staff());
            Map<String,Object> b=row("key","it-"+token(),"value","synthetic","updated_by_staff_id",s,"updated_at_epoch_ms",NOW);
            valid(c,"settings",b);
            invalidNamed(c,"t09_settings_01","settings",change(b,"version",0),"chk_settings_version",4025);
            insert(c,"settings",b);
            invalidNamed(c,"t09_settings_02","settings",b,"PRIMARY",1062);
        });
    }

    @Test void t09_backup_history() throws SQLException {
        rollbackCase(c -> {
            Map<String,Object> b=row("execution_type","AUTO","started_at_epoch_ms",NOW,"result","RUNNING");
            valid(c,"backup_history",b);
            valid(c,"backup_history",change(b,"execution_type","MANUAL","result","SUCCESS","file_size",0));
            valid(c,"backup_history",change(b,"result","FAILURE"));
            invalidNamed(c,"t09_backup_history_01","backup_history",change(b,"execution_type","BAD"),"chk_backup_history_execution_type",4025);
            invalidNamed(c,"t09_backup_history_02","backup_history",change(b,"result","BAD"),"chk_backup_history_result",4025);
            invalidNamed(c,"t09_backup_history_03","backup_history",change(b,"file_size",-1),"chk_backup_history_file_size",4025);
            invalidNamed(c,"t09_backup_history_04","backup_history",change(b,"file_hash","bad"),"chk_backup_history_file_hash",4025);
        });
    }

    @Test void t10Boundaries() throws SQLException {
        rollbackCase(c -> {
            Map<String,Object> urow=user();
            valid(c,"users",change(urow,"name","x".repeat(100),"name_kana","x".repeat(100)));
            valid(c,"users",change(urow,"name","\uD83D\uDE00".repeat(100),"name_kana",null));
            invalidNamed(c,"t10Boundaries_01","users",change(urow,"name","x".repeat(101)),"N/A",1406);
            invalidNamed(c,"t10Boundaries_02","users",change(urow,"name_kana","x".repeat(101)),"N/A",1406);
            invalidNamed(c,"t10Boundaries_03","users",change(urow,"name",null),"N/A",1048);
            valid(c,"staff",change(staff(),"login_id","a".repeat(64)));
            invalidNamed(c,"t10Boundaries_04","staff",change(staff(),"login_id","a".repeat(65)),"N/A",1406);
            // Strict ASCII conversion behaviour is verified on the approved server in C.
            long u=insert(c,"users",urow), s=insert(c,"staff",staff());
            valid(c,"attendance",change(attendance(u),"note","x".repeat(500)));
            invalidNamed(c,"t10Boundaries_05","attendance",change(attendance(u),"note","x".repeat(501)),"N/A",1406);
            long a=insert(c,"attendance",attendance(u));
            valid(c,"attendance_history",change(history(a,s),"reason","x".repeat(500)));
            invalidNamed(c,"t10Boundaries_06","attendance_history",change(history(a,s),"reason","x".repeat(501)),"N/A",1406);
            invalidNamed(c,"t10Boundaries_07","qr_credentials",change(qr(u,s),"token_hash","a".repeat(63)),"chk_qr_credentials_token_hash",4025);
            invalidNamed(c,"t10Boundaries_08","qr_credentials",change(qr(u,s),"token_hash","a".repeat(65)),"N/A",1406);
        });
    }
    @Test void t11ActiveAttendanceUnique() throws SQLException {
        rollbackCase(c -> {
            long u=insert(c,"users",user());
            insert(c,"attendance",attendance(u));
            invalidNamed(c,"t11ActiveAttendanceUnique_01","attendance",attendance(u),"uq_attendance_active",1062);
            assertEquals(1L,scalar(c,"SELECT COUNT(*) FROM attendance WHERE user_id=? AND active_slot=1",u));
        });
    }
    @Test void t12RestoreConflict() throws SQLException {
        rollbackCase(c -> {
            long u=insert(c,"users",user()), s=insert(c,"staff",staff());
            var deleted=change(attendance(u),"is_deleted",1,"deleted_at_epoch_ms",NOW,"deleted_by_staff_id",s);
            long d=insert(c,"attendance",deleted);
            insert(c,"attendance",deleted);
            insert(c,"attendance",attendance(u));
            invalidNamed(c,"t12RestoreConflict_01","attendance",attendance(u),"uq_attendance_active",1062);
            rejectEvidence(c, "T12_RESTORE_CONFLICT", "attendance", "uq_attendance_active", () -> update(c,"UPDATE attendance SET is_deleted=0,deleted_at_epoch_ms=NULL,deleted_by_staff_id=NULL WHERE id=?",d),1062);
            assertEquals(3L,scalar(c,"SELECT COUNT(*) FROM attendance WHERE user_id=?",u));
            assertEquals(2L,scalar(c,"SELECT COUNT(*) FROM attendance WHERE user_id=? AND active_slot IS NULL",u));
            assertEquals(1L,scalar(c,"SELECT COUNT(*) FROM attendance WHERE user_id=? AND active_slot=1",u));
        });
    }
    @Test void t13ActiveQrUnique() throws SQLException {
        rollbackCase(c -> {
            long u=insert(c,"users",user()),s=insert(c,"staff",staff());
            var active=qr(u,s);
            insert(c,"qr_credentials",active);
            invalidNamed(c,"t13ActiveQrUnique_01","qr_credentials",qr(u,s),"uq_qr_credentials_active",1062);
            invalidNamed(c,"t13ActiveQrUnique_02","qr_credentials",change(active,"revoked_at_epoch_ms",NOW),"uq_qr_credentials_token_hash",1062);
            for(int i=0;i<2;i++) insert(c,"qr_credentials",change(qr(u,s),"revoked_at_epoch_ms",NOW));
            assertEquals(2L,scalar(c,"SELECT COUNT(*) FROM qr_credentials WHERE user_id=? AND active_slot IS NULL",u));
            assertEquals(1L,scalar(c,"SELECT COUNT(*) FROM qr_credentials WHERE user_id=? AND active_slot=1",u));
        });
    }
    // C-02A: these cases remain unreachable until both fixed guards are separately approved.
    // Committed synthetic fixtures are retained; no physical delete or automatic retry.
    // A later approved execution must provision the shared RUN_ID before any fixture work.
    private final String runId = null;
    private record Fixture(long u, long other, long staffId, long attendanceId) { }

    private static long connectionId(Connection c) throws SQLException {
        return scalar(c, "SELECT CONNECTION_ID()");
    }
    private static void begin(Connection c) throws SQLException {
        assertEquals(2L, scalar(c, "SELECT @@session.innodb_lock_wait_timeout"));
        assertEquals(Connection.TRANSACTION_REPEATABLE_READ, c.getTransactionIsolation());
        c.setAutoCommit(false);
    }
    private static void distinct(Connection a, Connection b) throws SQLException {
        assertTrue(connectionId(a) != connectionId(b), "Independent physical connections required");
    }
    private Fixture fixture(boolean withAttendance) throws SQLException {
        try (Connection c=openApprovedConnection()) {
            begin(c);
            try {
                long u=insert(c,"users",change(user(),"name","Synthetic "+runId));
                long other=insert(c,"users",user());
                long s=insert(c,"staff",staff());
                long a=withAttendance ? insert(c,"attendance",attendance(u)) : 0L;
                System.out.printf("RUN_ID=%s FIXTURE_COMMIT_PLANNED=%d,%d,%d,%d%n",runId,u,other,s,a);
                c.commit();
                System.out.printf("RUN_ID=%s FIXTURE_USER=%d OTHER_USER=%d STAFF=%d ATTENDANCE=%d RETAINED=Yes%n",runId,u,other,s,a);
                return new Fixture(u,other,s,a);
            } catch (SQLException | RuntimeException | Error ex) {
                c.rollback();
                throw ex;
            }
        }
    }
    private static void lockUser(Connection c,long u) throws SQLException {
        assertEquals(u,scalar(c,"SELECT id FROM users WHERE id=? FOR UPDATE",u));
    }
    private static void assertVersion(Connection c,long u,long expected) throws SQLException {
        assertEquals(expected,scalar(c,"SELECT version FROM users WHERE id=?",u));
    }
    private void txEvidence(String id,String result,long start) {
        System.out.printf("RUN_ID=%s CASE=%s TX_RESULT=%s ELAPSED_MS=%d%n",runId,id,result,(System.nanoTime()-start)/1_000_000);
    }
    private static void await(java.util.concurrent.CountDownLatch latch) throws InterruptedException {
        if (!latch.await(5,java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("BARRIER_TIMEOUT");
    }
    private static <T> T done(java.util.concurrent.Future<T> f) throws Exception {
        return f.get(15,java.util.concurrent.TimeUnit.SECONDS);
    }
    private static void stopWorkers(java.util.concurrent.ExecutorService executor) throws InterruptedException {
        executor.shutdownNow();
        assertTrue(executor.awaitTermination(5,java.util.concurrent.TimeUnit.SECONDS),"WORKER_TERMINATION_UNCONFIRMED");
    }
    @Test @org.junit.jupiter.api.Timeout(30)
    void t14CommitAcrossConnections() throws SQLException {
        long start=System.nanoTime();
        try (Connection a=openApprovedConnection(); Connection b=openApprovedConnection()) {
            distinct(a,b); begin(a); begin(b);
            try {
                var values=change(user(),"name","Synthetic "+runId);
                long u=insert(a,"users",values);
                assertEquals(0L,scalar(b,"SELECT COUNT(*) FROM users WHERE id=?",u));
                b.rollback();
                var committedState=state(a,"users");
                System.out.printf("RUN_ID=%s CASE=T14 PLANNED_RETAINED_USER=%d%n",runId,u);
                a.commit();
                assertEquals(committedState,state(b,"users"),"Committed full row state");
                assertEquals(1L,scalar(b,"SELECT COUNT(*) FROM users WHERE id=? AND name=? AND status='ACTIVE' AND version=1",u,values.get("name")));
                assertVersion(b,u,1);
                System.out.printf("RUN_ID=%s CASE=T14 RETAINED_USER=%d CONNECTION_A=%d CONNECTION_B=%d%n",runId,u,connectionId(a),connectionId(b));
                txEvidence("T14","COMMIT_VISIBLE",start);
            } finally { try { a.rollback(); } finally { b.rollback(); } }
        }
    }
    @Test @org.junit.jupiter.api.Timeout(30)
    void t15FullRollback() throws SQLException {
        long start=System.nanoTime(); Fixture f=fixture(false);
        try (Connection a=openApprovedConnection(); Connection b=openApprovedConnection()) {
            distinct(a,b); begin(a); begin(b);
            try {
                var before=state(b,"users"); b.rollback();
                assertEquals(1,update(a,"UPDATE users SET version=version+1,name=? WHERE id=?","Synthetic changed",f.u()));
                assertEquals(2L,scalar(a,"SELECT version FROM users WHERE id=?",f.u()));
                try { throw new IllegalStateException("SYNTHETIC_FAILURE"); }
                catch (IllegalStateException ex) { assertEquals("SYNTHETIC_FAILURE",ex.getMessage(),"Expected synthetic failure"); a.rollback(); }
                assertEquals(before,state(b,"users"),"Full rollback row state");
                txEvidence("T15","FULL_ROLLBACK_VERIFIED",start);
            } finally { try { a.rollback(); } finally { b.rollback(); } }
        }
    }
    @Test @org.junit.jupiter.api.Timeout(30)
    void t16AtomicHistoryFullRollback() throws SQLException {
        long start=System.nanoTime(); Fixture f=fixture(true);
        try (Connection a=openApprovedConnection(); Connection b=openApprovedConnection()) {
            distinct(a,b); begin(a); begin(b);
            try {
                var before=state(b,"attendance"); var histories=state(b,"attendance_history"); b.rollback();
                assertEquals(1,update(a,"UPDATE attendance SET version=version+1,actual_end_at_epoch_s=?,end_method='MANUAL' WHERE id=?",NOW/1000,f.attendanceId()));
                SQLException failure=assertThrows(SQLException.class,()->insert(a,"attendance_history",change(history(f.attendanceId(),f.staffId()),"after_data","{")));
                assertEquals(4025,failure.getErrorCode());
                assertTrue(expectedState(4025,safeState(failure)));
                assertEquals("chk_attendance_history_after_json",observedConstraint(failure),"Expected history CHECK");
                a.rollback();
                assertEquals(before,state(b,"attendance"),"Attendance full rollback");
                assertEquals(histories,state(b,"attendance_history"),"History full rollback");
                txEvidence("T16","FULL_ROLLBACK_VERIFIED",start);
            } finally { try { a.rollback(); } finally { b.rollback(); } }
        }
    }
    @Test @org.junit.jupiter.api.Timeout(30)
    void t17OptimisticLock() throws Exception {
        long start=System.nanoTime(); Fixture f=fixture(false);
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        var read=new java.util.concurrent.CountDownLatch(1);
        var committed=new java.util.concurrent.CountDownLatch(1);
        try (Connection a=openApprovedConnection()) {
            begin(a); long aid=connectionId(a);
            try {
                assertVersion(a,f.u(),1);
                var future=executor.submit(()->{
                    try (Connection b=openApprovedConnection()) {
                        begin(b);
                        try {
                            assertTrue(aid!=connectionId(b)); assertVersion(b,f.u(),1); read.countDown(); await(committed);
                            return update(b,"UPDATE users SET version=version+1 WHERE id=? AND version=1",f.u());
                        } finally { b.rollback(); }
                    }
                });
                await(read); assertEquals(1,update(a,"UPDATE users SET version=version+1 WHERE id=? AND version=1",f.u()));
                a.commit(); committed.countDown(); assertEquals(0,done(future).intValue());
                assertVersion(a,f.u(),2); txEvidence("T17","ONE_WINNER",start);
            } finally { try { a.rollback(); } finally { committed.countDown(); stopWorkers(executor); } }
        }
    }
    @Test @org.junit.jupiter.api.Timeout(30)
    void t18RowLockAndRegistration() throws Exception {
        long start=System.nanoTime(); Fixture f=fixture(false);
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        var attempting=new java.util.concurrent.CountDownLatch(1);
        try (Connection a=openApprovedConnection()) {
            begin(a); long aid=connectionId(a);
            try {
                lockUser(a,f.u());
                assertEquals(0L,scalar(a,"SELECT COUNT(*) FROM attendance WHERE user_id=? AND attendance_date=? AND active_slot=1",f.u(),DAY));
                var future=executor.submit(()->{
                    try (Connection b=openApprovedConnection()) {
                        begin(b);
                        try {
                            assertTrue(aid!=connectionId(b)); lockUser(b,f.other()); b.rollback();
                            attempting.countDown(); long waitStart=System.nanoTime(); lockUser(b,f.u());
                            long found=scalar(b,"SELECT COUNT(*) FROM attendance WHERE user_id=? AND attendance_date=? AND active_slot=1",f.u(),DAY);
                            System.out.printf("RUN_ID=%s CASE=T18 LOCK_CALL_MS=%d%n",runId,(System.nanoTime()-waitStart)/1_000_000);
                            return found;
                        } finally { b.rollback(); }
                    }
                });
                await(attempting);
                long id=insert(a,"attendance",attendance(f.u())); insert(a,"attendance_history",history(id,f.staffId()));
                a.commit(); assertEquals(1L,done(future).longValue());
                assertEquals(1L,scalar(a,"SELECT COUNT(*) FROM attendance WHERE user_id=? AND attendance_date=? AND active_slot=1",f.u(),DAY));
                assertEquals(1L,scalar(a,"SELECT COUNT(*) FROM attendance_history WHERE attendance_id=? AND operation_type='CREATE'",id));
                System.out.printf("RUN_ID=%s CASE=T18 RETAINED_ATTENDANCE=%d%n",runId,id);
                txEvidence("T18","ONE_REGISTRATION",start);
            } finally { try { a.rollback(); } finally { stopWorkers(executor); } }
        }
    }
    @Test @org.junit.jupiter.api.Timeout(30)
    void t19LockTimeout() throws Exception {
        long start=System.nanoTime(); Fixture f=fixture(false);
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        try (Connection a=openApprovedConnection()) {
            begin(a); long aid=connectionId(a);
            try {
                var before=state(a,"users"); a.rollback(); lockUser(a,f.u());
                var future=executor.submit(()->{
                    try(Connection b=openApprovedConnection()) {
                        begin(b);
                        try {
                            assertTrue(aid!=connectionId(b));
                            assertEquals(1,update(b,"UPDATE users SET version=version+1 WHERE id=?",f.other()));
                            long waiting=System.nanoTime();
                            SQLException ex=assertThrows(SQLException.class,()->lockUser(b,f.u()));
                            assertEquals(1205,ex.getErrorCode()); assertEquals("HY000",safeState(ex),"Timeout SQLState");
                            System.out.printf("RUN_ID=%s CASE=T19_TIMEOUT CODE=%d SQLSTATE=%s WAIT_MS=%d%n",runId,ex.getErrorCode(),safeState(ex),(System.nanoTime()-waiting)/1_000_000);
                        } finally { b.rollback(); }
                        return true;
                    }
                });
                assertTrue(done(future)); a.rollback();
                try(Connection observer=openApprovedConnection()) {
                    distinct(a,observer); begin(observer);
                    try { assertEquals(before,state(observer,"users"),"Timeout full rollback"); }
                    finally { observer.rollback(); }
                }
                txEvidence("T19_TIMEOUT","FULL_ROLLBACK_NO_RETRY",start);
            } finally { try { a.rollback(); } finally { stopWorkers(executor); } }
        }
    }
    private int deadlockWorker(long first,long second,java.util.concurrent.CountDownLatch barrier,
            java.util.concurrent.ConcurrentLinkedQueue<Long> ids) throws Exception {
        try (Connection c=openApprovedConnection()) {
            begin(c);
            try {
                ids.add(connectionId(c));
                assertEquals(1,update(c,"UPDATE users SET version=version+1 WHERE id=?",first));
                barrier.countDown(); await(barrier);
                try { lockUser(c,second); return 0; }
                catch(SQLException ex) {
                    assertEquals(1213,ex.getErrorCode()); assertEquals("40001",safeState(ex),"Deadlock SQLState");
                    System.out.printf("RUN_ID=%s CASE=T19_DEADLOCK CODE=%d SQLSTATE=%s%n",runId,ex.getErrorCode(),safeState(ex));
                    return ex.getErrorCode();
                }
            } finally { c.rollback(); }
        }
    }
    @Test @org.junit.jupiter.api.Timeout(30)
    void t19Deadlock() throws Exception {
        long start=System.nanoTime(); Fixture f=fixture(false);
        var executor=java.util.concurrent.Executors.newFixedThreadPool(2);
        var barrier=new java.util.concurrent.CountDownLatch(2);
        var ids=new java.util.concurrent.ConcurrentLinkedQueue<Long>();
        try(Connection observer=openApprovedConnection()) {
            begin(observer);
            try {
                var before=state(observer,"users"); observer.rollback();
                var a=executor.submit(()->deadlockWorker(f.u(),f.other(),barrier,ids));
                var b=executor.submit(()->deadlockWorker(f.other(),f.u(),barrier,ids));
                int x=done(a), y=done(b);
                assertTrue((x==1213 && y==0)||(x==0 && y==1213));
                assertEquals(2,Set.copyOf(ids).size()); assertTrue(!ids.contains(connectionId(observer)));
                assertEquals(before,state(observer,"users"),"Deadlock full rollback");
                txEvidence("T19_DEADLOCK","FULL_ROLLBACK_NO_RETRY",start);
            } finally { try { observer.rollback(); } finally { stopWorkers(executor); } }
        }
    }

    @Test void t09AdditionalMasterAndScheduleCases() throws SQLException {
        rollbackCase(c -> {
            long u=insert(c,"users",user()), st=insert(c,"staff",staff());
            var staffRow=staff();
            valid(c,"staff",change(staffRow,"is_active",1,"must_change_password",1,"failed_login_count",0,"auth_version",1,"version",1));
            invalidNamed(c,"T09_LOGIN_EMPTY","staff",change(staffRow,"login_id",""),"chk_staff_login_id",4025);
            invalidNamed(c,"T09_LOGIN_SPACE","staff",change(staffRow,"login_id","a b"),"chk_staff_login_id",4025);
            var terminalRow=terminal(st);
            valid(c,"terminals",change(terminalRow,"expires_at_epoch_ms",NOW+1,"revoked_at_epoch_ms",NOW,"revoked_by_staff_id",st,"is_active",0));
            invalidNamed(c,"T09_TERMINAL_EXPIRY_BEFORE","terminals",change(terminalRow,"expires_at_epoch_ms",NOW-1),"chk_terminals_expiry",4025);
            var status=row("user_id",u,"effective_from_date",DAY,"status","ACTIVE","enrollment_start_date",DAY,"recorded_by_staff_id",st,"recorded_at_epoch_ms",NOW);
            valid(c,"user_status_history",change(status,"enrollment_end_date",DAY));
            for (String table : List.of("user_schedules","daily_schedules")) {
                String dateColumn=table.equals("user_schedules") ? "effective_from_date" : "schedule_date";
                var plan=row("user_id",u,dateColumn,DAY,"updated_by_staff_id",st,"created_at_epoch_ms",NOW,"updated_at_epoch_ms",NOW);
                valid(c,table,change(plan,"start_time",null,"end_time",null));
                valid(c,table,change(plan,"start_time","23:59:00","end_time",null));
                valid(c,table,change(plan,"start_time",null,"end_time","00:00:00"));
                valid(c,table,change(plan,"start_time","23:59:00","end_time","23:59:00"));
                invalidNamed(c,"T09_"+table+"_END_NEG",table,change(plan,"end_time","-00:01:00"),"chk_"+table+"_end_time",4025);
                invalidNamed(c,"T09_"+table+"_START_24",table,change(plan,"start_time","24:00:00"),"chk_"+table+"_start_time",4025);
                invalidNamed(c,"T09_"+table+"_START_SECONDS",table,change(plan,"start_time","00:00:01"),"chk_"+table+"_start_time",4025);
                invalidNamed(c,"T09_"+table+"_END_SECONDS",table,change(plan,"end_time","23:58:59"),"chk_"+table+"_end_time",4025);
            }
        });
    }

    @Test void t09AdditionalAttendanceAndHistoryCases() throws SQLException {
        rollbackCase(c -> {
            long u=insert(c,"users",user()), st=insert(c,"staff",staff());
            var b=attendance(u);
            valid(c,"attendance",change(b,"start_method","QR","end_method","MANUAL","actual_end_at_epoch_s",NOW/1000+1));
            valid(c,"attendance",change(b,"attendance_type","REMOTE","end_method","MANUAL","actual_end_at_epoch_s",NOW/1000));
            valid(c,"attendance",change(b,"schedule_source","DAILY","scheduled_end_time","23:59:00"));
            valid(c,"attendance",change(b,"schedule_source","CORRECTION","scheduled_start_time","00:00:00","scheduled_end_time","00:00:00"));
            var absent=change(b,"attendance_type","ABSENT","actual_start_at_epoch_s",null,"start_method",null);
            invalidNamed(c,"T09_ABSENT_METHOD","attendance",change(absent,"start_method","MANUAL"),"chk_attendance_actual_shape",4025);
            invalidNamed(c,"T09_ABSENT_END","attendance",change(absent,"actual_end_at_epoch_s",NOW/1000),"UNSPECIFIED",4025);
            invalidNamed(c,"T09_END_ONLY","attendance",change(b,"actual_start_at_epoch_s",null,"start_method",null,"actual_end_at_epoch_s",NOW/1000,"end_method","MANUAL"),"UNSPECIFIED",4025);
            invalidNamed(c,"T09_START_METHOD_NULL","attendance",change(b,"start_method",null),"chk_attendance_actual_shape",4025);
            invalidNamed(c,"T09_END_METHOD_WITHOUT_END","attendance",change(b,"end_method","MANUAL"),"chk_attendance_actual_shape",4025);
            invalidNamed(c,"T09_END_METHOD_BAD","attendance",change(b,"actual_end_at_epoch_s",NOW/1000,"end_method","BAD"),"chk_attendance_end_method",4025);
            invalidNamed(c,"T09_REMOTE_QR_END","attendance",change(b,"attendance_type","REMOTE","actual_end_at_epoch_s",NOW/1000,"end_method","QR"),"chk_attendance_remote_method",4025);
            invalidNamed(c,"T09_SCHEDULE_SOURCE_BAD","attendance",change(b,"schedule_source","BAD"),"chk_attendance_schedule_source",4025);
            invalidNamed(c,"T09_UNSET_END","attendance",change(b,"scheduled_end_time","12:00:00"),"chk_attendance_schedule_unset",4025);
            invalidNamed(c,"T09_SCHEDULE_START_NEG","attendance",change(b,"schedule_source","BASE","scheduled_start_time","-00:01:00"),"chk_attendance_scheduled_start_time",4025);
            invalidNamed(c,"T09_SCHEDULE_END_24","attendance",change(b,"schedule_source","BASE","scheduled_end_time","24:00:00"),"chk_attendance_scheduled_end_time",4025);
            invalidNamed(c,"T09_SCHEDULE_START_SECONDS","attendance",change(b,"schedule_source","BASE","scheduled_start_time","12:00:01"),"chk_attendance_scheduled_start_time",4025);
            invalidNamed(c,"T09_SCHEDULE_END_SECONDS","attendance",change(b,"schedule_source","BASE","scheduled_end_time","12:00:01"),"chk_attendance_scheduled_end_time",4025);
            invalidNamed(c,"T09_SCHEDULE_REVERSE","attendance",change(b,"schedule_source","BASE","scheduled_start_time","12:00:00","scheduled_end_time","11:59:00"),"chk_attendance_time_order",4025);
            invalidNamed(c,"T09_DELETE_FLAG","attendance",change(b,"is_deleted",2),"UNSPECIFIED",4025);
            invalidNamed(c,"T09_ACTIVE_DELETE_DATE","attendance",change(b,"deleted_at_epoch_ms",NOW),"chk_attendance_delete_fields",4025);
            invalidNamed(c,"T09_DELETED_MISSING_STAFF","attendance",change(b,"is_deleted",1,"deleted_at_epoch_ms",NOW),"chk_attendance_delete_fields",4025);
            long a=insert(c,"attendance",b);
            var h=history(a,st);
            invalidNamed(c,"T09_CREATE_BEFORE","attendance_history",change(h,"before_data",JSON),"chk_attendance_history_before_presence",4025);
            assertEquals(0L,scalar(c,"SELECT COUNT(*) FROM attendance WHERE id=-1"));
            assertEquals(0L,scalar(c,"SELECT COUNT(*) FROM staff WHERE id=-1"));
            invalidNamed(c,"T09_HISTORY_ATTENDANCE_FK","attendance_history",change(h,"attendance_id",-1L),"fk_attendance_history_attendance_id",1452);
            invalidNamed(c,"T09_HISTORY_STAFF_FK","attendance_history",change(h,"staff_id",-1L),"fk_attendance_history_staff_id",1452);
        });
    }

    @Test void t09AdditionalQrAndOperationCases() throws SQLException {
        rollbackCase(c -> {
            long u=insert(c,"users",user()), st=insert(c,"staff",staff());
            long a=insert(c,"attendance",attendance(u)), t=insert(c,"terminals",terminal(st));
            var b=row("request_id",token(),"terminal_id",t,"request_fingerprint",hash(),"result_code","SYNTHETIC","processed_at_epoch_ms",NOW);
            var success=change(b,"result_type","CHECK_OUT","user_id",u,"attendance_id",a,"actual_at_epoch_s",NOW/1000,"result_snapshot",JSON);
            valid(c,"qr_requests",success);
            for (String column : List.of("user_id","attendance_id","actual_at_epoch_s","result_snapshot")) {
                invalidNamed(c,"T09_QR_SUCCESS_NULL_"+column,"qr_requests",change(success,column,null),"chk_qr_requests_result_shape",4025);
            }
            var log=row("operated_at_epoch_ms",NOW,"actor_type","SYSTEM","operation_type","SYNTHETIC","result","SUCCESS");
            valid(c,"operation_logs",change(log,"actor_id",null));
            valid(c,"operation_logs",change(log,"actor_type","STAFF","actor_id",st));
            for (String column : List.of("operated_at_epoch_ms","actor_type","operation_type","result")) {
                invalidNamed(c,"T09_LOG_NULL_"+column,"operation_logs",change(log,column,null),"N/A",1048);
            }
            var setting=row("key","it-"+token(),"value","synthetic","updated_by_staff_id",st,"updated_at_epoch_ms",NOW,"version",1);
            valid(c,"settings",setting);
            for (String column : List.of("key","value","updated_by_staff_id","version","updated_at_epoch_ms")) {
                invalidNamed(c,"T09_SETTINGS_NULL_"+column,"settings",change(setting,column,null),"N/A",1048);
            }
            var backup=row("execution_type","MANUAL","started_at_epoch_ms",NOW,"result","SUCCESS");
            valid(c,"backup_history",change(backup,"file_size",0,"file_hash",hash(),"executed_by_staff_id",null));
        });
    }

    @Test void t10AdditionalBoundaries() throws SQLException {
        rollbackCase(c -> {
            var urow=user();
            String supplementary="\uD83D\uDE00";
            valid(c,"users",change(urow,"name",supplementary.repeat(100),"name_kana",supplementary.repeat(100)));
            invalidNamed(c,"T10_NAME_SUPPLEMENTARY_101","users",change(urow,"name",supplementary.repeat(101)),"N/A",1406);
            invalidNamed(c,"T10_KANA_SUPPLEMENTARY_101","users",change(urow,"name_kana",supplementary.repeat(101)),"N/A",1406);
            valid(c,"users",change(urow,"name_kana",null,"enrollment_end_date",null));
            var stRow=staff();
            // Strict conversion may reject at character conversion or at the CHECK; silent acceptance fails.
            invalidNamed(c,"T10_LOGIN_NON_ASCII","staff",change(stRow,"login_id","it-\u3042"),"UNSPECIFIED",1366,4025);
            long u=insert(c,"users",urow), st=insert(c,"staff",stRow);
            var terminalRow=terminal(st);
            valid(c,"terminals",change(terminalRow,"token_hash","a".repeat(64)));
            invalidNamed(c,"T10_TERMINAL_HASH_63","terminals",change(terminalRow,"token_hash","a".repeat(63)),"chk_terminals_token_hash",4025);
            invalidNamed(c,"T10_TERMINAL_HASH_65","terminals",change(terminalRow,"token_hash","a".repeat(65)),"N/A",1406);
            invalidNamed(c,"T10_TERMINAL_HASH_UPPER","terminals",change(terminalRow,"token_hash","A".repeat(64)),"chk_terminals_token_hash",4025);
            var qrRow=qr(u,st);
            valid(c,"qr_credentials",change(qrRow,"token_hash","b".repeat(64)));
            invalidNamed(c,"T10_QR_HASH_UPPER","qr_credentials",change(qrRow,"token_hash","B".repeat(64)),"chk_qr_credentials_token_hash",4025);
            invalidNamed(c,"T10_QR_HASH_NON_ASCII","qr_credentials",change(qrRow,"token_hash","b".repeat(63)+"\u3042"),"UNSPECIFIED",1366,4025);
            var att=attendance(u);
            valid(c,"attendance",change(att,"note",null));
            valid(c,"attendance",change(att,"note",supplementary.repeat(500)));
            invalidNamed(c,"T10_NOTE_SUPPLEMENTARY_501","attendance",change(att,"note",supplementary.repeat(501)),"N/A",1406);
            long a=insert(c,"attendance",att), t=insert(c,"terminals",terminalRow);
            var h=history(a,st);
            valid(c,"attendance_history",change(h,"reason",null));
            valid(c,"attendance_history",change(h,"reason",supplementary.repeat(500)));
            invalidNamed(c,"T10_REASON_SUPPLEMENTARY_501","attendance_history",change(h,"reason",supplementary.repeat(501)),"N/A",1406);
            invalidNamed(c,"T10_HISTORY_AFTER_NULL","attendance_history",change(h,"after_data",null),"N/A",1048);
            var request=row("request_id",token(),"terminal_id",t,"request_fingerprint",hash(),"result_code","SYNTHETIC","processed_at_epoch_ms",NOW);
            valid(c,"qr_requests",change(request,"request_fingerprint","c".repeat(64)));
            invalidNamed(c,"T10_FINGERPRINT_63","qr_requests",change(request,"request_fingerprint","c".repeat(63)),"chk_qr_requests_request_fingerprint",4025);
            invalidNamed(c,"T10_FINGERPRINT_65","qr_requests",change(request,"request_fingerprint","c".repeat(65)),"N/A",1406);
            var backup=row("execution_type","AUTO","started_at_epoch_ms",NOW,"result","RUNNING");
            valid(c,"backup_history",change(backup,"file_hash","d".repeat(64)));
            invalidNamed(c,"T10_BACKUP_HASH_63","backup_history",change(backup,"file_hash","d".repeat(63)),"chk_backup_history_file_hash",4025);
            invalidNamed(c,"T10_BACKUP_HASH_65","backup_history",change(backup,"file_hash","d".repeat(65)),"N/A",1406);
        });
    }
}
