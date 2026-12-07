package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;

/** IMP01-T08–19: independent DB only. No connection implementation until C approval. */
class FoundationDatabaseIT {
    private static final long NOW = 1764547200000L;
    private static final String DAY = "2026-01-15";
    private static final String JSON = "{\"schemaVersion\":1}";

    @BeforeEach
    void requireApprovedEnvironment() {
        // B-3 deliberately has no approved physical DB or DML permission.
        // A Maven profile, system property or environment variable cannot unlock this.
        throw new IllegalStateException("IMP01C_DB_TEST_NOT_APPROVED");
    }

    private static Connection openApprovedConnection() {
        // C must implement fixed-policy validation before obtaining any connection.
        // No DriverManager, DataSource, Spring context or credentials in B-3.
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

    // Table counts assume the separately approved exclusive test schema and session policy in C.
    // Check before savepoint rollback too: rollback alone must not hide unexpected row changes.
    private static void rejectEvidence(Connection c, String label, String table,
            String expectedConstraint, SqlAction action, int... codes) throws SQLException {
        long before = countRows(c, table);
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
        } finally {
            c.rollback(sp);
            c.releaseSavepoint(sp);
            long restored = countRows(c, table);
            System.out.printf("CASE=%s ROWS_AFTER_SAVEPOINT_ROLLBACK=%d%n", label, restored);
            assertEquals(before, restored, "Savepoint row count mismatch: " + label);
        }
    }

    private static void invalidNamed(Connection c, String label, String table,
            Map<String,Object> values, String expectedConstraint, int... codes) throws SQLException {
        rejectEvidence(c, label, table, expectedConstraint, () -> insert(c, table, values), codes);
    }

    private static void invalid(Connection c, String table, Map<String,Object> values, int... codes) throws SQLException {
        // Existing cases retain their vendor-code checks; exact constraint attribution is still reviewed in C.
        invalidNamed(c, "LEGACY_" + table, table, values, "UNSPECIFIED", codes);
    }
    private static void valid(Connection c, String table, Map<String,Object> values) throws SQLException {
        long before = countRows(c, table);
        Savepoint sp = c.setSavepoint();
        try {
            insert(c, table, values);
            long after = countRows(c, table);
            System.out.printf("CASE=VALID_%s ROWS_BEFORE=%d ROWS_AFTER_INSERT=%d%n", table, before, after);
            assertEquals(before + 1, after);
        } finally {
            c.rollback(sp);
            c.releaseSavepoint(sp);
            assertEquals(before, countRows(c, table));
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
            invalid(c,"attendance",attendance(-1),1452);
            rejectEvidence(c, "T08_PARENT_RESTRICT", "users", "fk_attendance_user_id", () -> update(c,"UPDATE users SET id=-1 WHERE id=?",u),1451);
            assertEquals(u,scalar(c,"SELECT user_id FROM attendance WHERE id=?",a));
            assertEquals(1L,scalar(c,"SELECT COUNT(*) FROM staff WHERE id=?",s));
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
            invalid(c,"users",change(b,"status","UNKNOWN"),4025);
            invalid(c,"users",change(b,"enrollment_end_date","2026-01-14"),4025);
            invalid(c,"users",change(b,"version",0),4025);
        });
    }

    @Test void t09_staff() throws SQLException {
        rollbackCase(c -> {
            Map<String,Object> b=staff();
            valid(c,"staff",b);
            valid(c,"staff",change(b,"role","ADMIN"));
            valid(c,"staff",change(b,"is_active",0));
            valid(c,"staff",change(b,"must_change_password",0));
            invalid(c,"staff",change(b,"role","UNKNOWN"),4025);
            invalid(c,"staff",change(b,"is_active",2),4025);
            invalid(c,"staff",change(b,"must_change_password",2),4025);
            invalid(c,"staff",change(b,"failed_login_count",-1),4025);
            invalid(c,"staff",change(b,"version",0),4025);
            invalid(c,"staff",change(b,"auth_version",0),4025);
            invalid(c,"staff",change(b,"login_id","UPPER"),4025);
            insert(c,"staff",b);
            invalid(c,"staff",b,1062);
        });
    }

    @Test void t09_terminals() throws SQLException {
        rollbackCase(c -> {
            long u=insert(c,"users",user());
            long s=insert(c,"staff",staff());
            Map<String,Object> b=terminal(s);
            valid(c,"terminals",b);
            invalid(c,"terminals",change(b,"expires_at_epoch_ms",NOW),4025);
            invalid(c,"terminals",change(b,"revoked_at_epoch_ms",NOW-1),4025);
            invalid(c,"terminals",change(b,"token_hash","bad"),4025);
            invalid(c,"terminals",change(b,"is_active",2),4025);
            invalid(c,"terminals",change(b,"version",0),4025);
            insert(c,"terminals",b);
            invalid(c,"terminals",b,1062);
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
            invalid(c,"user_schedules",change(b,"start_time","-01:00:00"),4025);
            invalid(c,"user_schedules",change(b,"start_time","24:00:00"),4025);
            invalid(c,"user_schedules",change(b,"start_time","12:00:01"),4025);
            invalid(c,"user_schedules",change(b,"version",0),4025);
            invalid(c,"user_schedules",change(b,"start_time","12:00:00","end_time","11:00:00"),4025);
            insert(c,"user_schedules",b);
            invalid(c,"user_schedules",b,1062);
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
            invalid(c,"daily_schedules",change(b,"start_time","-01:00:00"),4025);
            invalid(c,"daily_schedules",change(b,"end_time","24:00:00"),4025);
            invalid(c,"daily_schedules",change(b,"end_time","12:00:01"),4025);
            invalid(c,"daily_schedules",change(b,"version",0),4025);
            invalid(c,"daily_schedules",change(b,"start_time","12:00:00","end_time","11:00:00"),4025);
            insert(c,"daily_schedules",b);
            invalid(c,"daily_schedules",b,1062);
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
            invalid(c,"user_status_history",change(b,"status","UNKNOWN"),4025);
            invalid(c,"user_status_history",change(b,"enrollment_end_date","2026-01-14"),4025);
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
            invalid(c,"attendance",change(b,"attendance_type","UNKNOWN"),4025);
            invalid(c,"attendance",change(b,"attendance_type","ABSENT"),4025);
            invalid(c,"attendance",change(b,"actual_start_at_epoch_s",null),4025);
            invalid(c,"attendance",change(b,"actual_end_at_epoch_s",NOW/1000+1),4025);
            invalid(c,"attendance",change(b,"start_method","BAD"),4025);
            invalid(c,"attendance",change(b,"attendance_type","REMOTE","start_method","QR"),4025);
            invalid(c,"attendance",change(b,"actual_end_at_epoch_s",NOW/1000-1,"end_method","MANUAL"),4025);
            invalid(c,"attendance",change(b,"scheduled_start_time","12:00:00"),4025);
            invalid(c,"attendance",change(b,"is_deleted",1),4025);
            invalid(c,"attendance",change(b,"version",0),4025);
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
            invalid(c,"attendance_history",change(b,"operation_type","BAD"),4025);
            invalid(c,"attendance_history",change(b,"operation_type","CORRECT"),4025);
            invalid(c,"attendance_history",change(b,"after_data","{"),4025);
            invalid(c,"attendance_history",change(b,"before_data","{","operation_type","CORRECT"),4025);
        });
    }

    @Test void t09_qr_credentials() throws SQLException {
        rollbackCase(c -> {
            long u=insert(c,"users",user());
            long s=insert(c,"staff",staff());
            Map<String,Object> b=qr(u,s);
            valid(c,"qr_credentials",b);
            valid(c,"qr_credentials",change(b,"revoked_at_epoch_ms",NOW,"revoked_by_staff_id",s));
            invalid(c,"qr_credentials",change(b,"token_hash","bad"),4025);
            invalid(c,"qr_credentials",change(b,"revoked_at_epoch_ms",NOW-1),4025);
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
            invalid(c,"qr_requests",change(b,"request_fingerprint","bad"),4025);
            invalid(c,"qr_requests",change(b,"result_snapshot","{"),4025);
            invalid(c,"qr_requests",change(b,"result_type","BAD"),4025);
            invalid(c,"qr_requests",change(b,"result_type","CHECK_IN"),4025);
            invalid(c,"qr_requests",change(b,"actual_at_epoch_s",NOW/1000),4025);
            insert(c,"qr_requests",b);
            invalid(c,"qr_requests",b,1062);
        });
    }

    @Test void t09_qr_scan_state() throws SQLException {
        rollbackCase(c -> {
            long u=insert(c,"users",user());
            long s=insert(c,"staff",staff());
            Map<String,Object> b=row("user_id",u,"last_success_at_epoch_ms",NOW);
            valid(c,"qr_scan_state",b);
            invalid(c,"qr_scan_state",change(b,"user_id",-1),1452);
            insert(c,"qr_scan_state",b);
            invalid(c,"qr_scan_state",b,1062);
        });
    }

    @Test void t09_operation_logs() throws SQLException {
        rollbackCase(c -> {
            Map<String,Object> b=row("operated_at_epoch_ms",NOW,"actor_type","SYSTEM","operation_type","SYNTHETIC","result","SUCCESS");
            valid(c,"operation_logs",b);
            valid(c,"operation_logs",change(b,"result","FAILURE"));
            invalid(c,"operation_logs",change(b,"result","BAD"),4025);
        });
    }

    @Test void t09_settings() throws SQLException {
        rollbackCase(c -> {
            long u=insert(c,"users",user());
            long s=insert(c,"staff",staff());
            Map<String,Object> b=row("key","it-"+token(),"value","synthetic","updated_by_staff_id",s,"updated_at_epoch_ms",NOW);
            valid(c,"settings",b);
            invalid(c,"settings",change(b,"version",0),4025);
            insert(c,"settings",b);
            invalid(c,"settings",b,1062);
        });
    }

    @Test void t09_backup_history() throws SQLException {
        rollbackCase(c -> {
            Map<String,Object> b=row("execution_type","AUTO","started_at_epoch_ms",NOW,"result","RUNNING");
            valid(c,"backup_history",b);
            valid(c,"backup_history",change(b,"execution_type","MANUAL","result","SUCCESS","file_size",0));
            valid(c,"backup_history",change(b,"result","FAILURE"));
            invalid(c,"backup_history",change(b,"execution_type","BAD"),4025);
            invalid(c,"backup_history",change(b,"result","BAD"),4025);
            invalid(c,"backup_history",change(b,"file_size",-1),4025);
            invalid(c,"backup_history",change(b,"file_hash","bad"),4025);
        });
    }

    @Test void t10Boundaries() throws SQLException {
        rollbackCase(c -> {
            Map<String,Object> urow=user();
            valid(c,"users",change(urow,"name","x".repeat(100),"name_kana","x".repeat(100)));
            valid(c,"users",change(urow,"name","\uD83D\uDE00".repeat(100),"name_kana",null));
            invalid(c,"users",change(urow,"name","x".repeat(101)),1406);
            invalid(c,"users",change(urow,"name_kana","x".repeat(101)),1406);
            invalid(c,"users",change(urow,"name",null),1048);
            valid(c,"staff",change(staff(),"login_id","a".repeat(64)));
            invalid(c,"staff",change(staff(),"login_id","a".repeat(65)),1406);
            // Strict ASCII conversion behaviour is verified on the approved server in C.
            long u=insert(c,"users",urow), s=insert(c,"staff",staff());
            valid(c,"attendance",change(attendance(u),"note","x".repeat(500)));
            invalid(c,"attendance",change(attendance(u),"note","x".repeat(501)),1406);
            long a=insert(c,"attendance",attendance(u));
            valid(c,"attendance_history",change(history(a,s),"reason","x".repeat(500)));
            invalid(c,"attendance_history",change(history(a,s),"reason","x".repeat(501)),1406);
            invalid(c,"qr_credentials",change(qr(u,s),"token_hash","a".repeat(63)),4025);
            invalid(c,"qr_credentials",change(qr(u,s),"token_hash","a".repeat(65)),1406);
        });
    }
    @Test void t11ActiveAttendanceUnique() throws SQLException {
        rollbackCase(c -> {
            long u=insert(c,"users",user());
            insert(c,"attendance",attendance(u));
            invalid(c,"attendance",attendance(u),1062);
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
            invalid(c,"attendance",attendance(u),1062);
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
            invalid(c,"qr_credentials",qr(u,s),1062);
            invalid(c,"qr_credentials",change(active,"revoked_at_epoch_ms",NOW),1062);
            for(int i=0;i<2;i++) insert(c,"qr_credentials",change(qr(u,s),"revoked_at_epoch_ms",NOW));
            assertEquals(2L,scalar(c,"SELECT COUNT(*) FROM qr_credentials WHERE user_id=? AND active_slot IS NULL",u));
            assertEquals(1L,scalar(c,"SELECT COUNT(*) FROM qr_credentials WHERE user_id=? AND active_slot=1",u));
        });
    }
    @Test void t15RollbackSavepointDraft() throws SQLException {
        rollbackCase(c -> {
            long u=insert(c,"users",user());
            Savepoint before=c.setSavepoint();
            assertEquals(1,update(c,"UPDATE users SET version=version+1 WHERE id=?",u));
            assertEquals(2L,scalar(c,"SELECT version FROM users WHERE id=?",u));
            c.rollback(before);
            assertEquals(1L,scalar(c,"SELECT version FROM users WHERE id=?",u));
            // Full transaction and separate connection evidence still required in C.
        });
    }
    @Test void t16AtomicHistorySavepointDraft() throws SQLException {
        rollbackCase(c -> {
            long u=insert(c,"users",user()),s=insert(c,"staff",staff());
            long a=insert(c,"attendance",attendance(u));
            Savepoint before=c.setSavepoint();
            assertEquals(1,update(c,"UPDATE attendance SET version=version+1, actual_end_at_epoch_s=?, end_method='MANUAL' WHERE id=?",NOW/1000,a));
            invalid(c,"attendance_history",change(history(a,s),"after_data","{"),4025);
            c.rollback(before);
            assertEquals(1L,scalar(c,"SELECT version FROM attendance WHERE id=?",a));
            assertEquals(1L,scalar(c,"SELECT COUNT(*) FROM attendance WHERE id=? AND actual_end_at_epoch_s IS NULL",a));
            assertEquals(0L,scalar(c,"SELECT COUNT(*) FROM attendance_history WHERE attendance_id=?",a));
            // C: full transaction rollback verified from separate connection.
        });
    }
    @Test void t14CommitPending() { fail("IMP01C_COMMIT_FIXTURE_AND_CLEANUP_NOT_APPROVED"); }
    @Test void t17OptimisticLockPending() { fail("IMP01C_COMMITTED_FIXTURE_AND_CONCURRENCY_NOT_APPROVED"); }
    @Test void t18RowLockPending() { fail("IMP01C_COMMITTED_FIXTURE_AND_LOCK_TIMING_NOT_APPROVED"); }
    @Test void t19LockFailurePending() { fail("IMP01C_TIMEOUT_AND_DEADLOCK_PLAN_NOT_APPROVED"); }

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
