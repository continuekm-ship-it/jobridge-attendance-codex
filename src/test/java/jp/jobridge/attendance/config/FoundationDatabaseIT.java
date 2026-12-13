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
 * future 15 s, and test 30 s for the transaction cases. C06 does not retry.
 */
class FoundationDatabaseIT {
    private static final long NOW = 1764547200000L;
    private static final String DAY = "2026-01-15";
    private static final String JSON = "{\"schemaVersion\":1}";
    private final C06DatabaseEntry.Session session;
    private final String runId;
    private final Set<String> keyCoverage = new HashSet<>();
    private Map<String, String> c06Retained;
    private static final Map<String, Set<Long>> C06_IDS = Map.of(
            "users", Set.of(31L, 32L, 33L, 34L, 35L), "staff", Set.of(28L, 29L), "attendance", Set.of(34L));

    FoundationDatabaseIT() {
        this(null);
    }

    private FoundationDatabaseIT(C06DatabaseEntry.Session session) {
        this.session = session;
        this.runId = session == null ? null : session.runId();
    }

    static FoundationDatabaseIT scoped(C06DatabaseEntry.Session session) {
        return new FoundationDatabaseIT(Objects.requireNonNull(session));
    }

    @BeforeEach
    void requireApprovedEnvironment() {
        // The standalone entry does not call the JUnit lifecycle or enable it.
        throw new IllegalStateException("IMP01C_DB_TEST_NOT_APPROVED");
    }

    private Connection openApprovedConnection() throws SQLException {
        if (session == null) throw new IllegalStateException("IMP01C_CONNECTION_NOT_APPROVED");
        return session.open();
    }

    @FunctionalInterface
    interface Work { void run(Connection c) throws SQLException; }

    private void requireC06Case() {
        if (session != null && session.c07()) throw new IllegalStateException("C07_EXCLUDES_C06_CASE");
    }

    private void rollbackCase(Work work) throws SQLException {
        requireC06Case();
        try (Connection c = openApprovedConnection()) {
            c.setAutoCommit(false);
            try { work.run(c); }
            catch (SQLException | RuntimeException | AssertionError failure) {
                session.stop(false);
                throw failure;
            }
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
        String sql = insertSql(table, List.copyOf(values.keySet()));
        if (sql == null) throw new IllegalArgumentException("C06_INSERT_COLUMNS");
        try (PreparedStatement ps = c.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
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

    static String observedConstraint(SQLException ex) {
        if (ex instanceof C06DatabaseEntry.ExpectedSqlFailure known) return known.constraint();
        String message = Objects.toString(ex.getMessage(), "");
        if (message.length() > 8_192) return "UNCONFIRMED";
        message = message.replaceFirst("^\\(conn=[0-9]+\\) ", "");
        String pattern = switch (ex.getErrorCode()) {
            case 4025 -> "^CONSTRAINT ['`\"]([A-Za-z0-9_]+)['`\"] failed(?: |$)";
            case 1451, 1452 -> ", CONSTRAINT ['`\"]([A-Za-z0-9_]+)['`\"] FOREIGN KEY ";
            case 1062 -> " for key ['`\"]([A-Za-z0-9_.]+)['`\"]$";
            default -> null;
        };
        if (pattern == null) return "UNCONFIRMED";
        var found = java.util.regex.Pattern.compile(pattern).matcher(message);
        if (!found.find()) return "UNCONFIRMED";
        String name = found.group(1);
        name = name.substring(name.lastIndexOf('.') + 1);
        return !found.find() && CONSTRAINT_NAMES.contains(name) ? name : "UNCONFIRMED";
    }

    static boolean expectedState(int code, String state) {
        return switch (code) {
            case 4025, 1451, 1452, 1062, 1048 -> "23000".equals(state);
            case 1406 -> "22001".equals(state);
            // Strict ASCII conversion: candidate MariaDB classifications; verify in C.
            case 1366 -> "HY000".equals(state) || "22007".equals(state);
            default -> false;
        };
    }

    static String safeState(SQLException ex) {
        String state = ex.getSQLState();
        return state != null && state.matches("[0-9A-Z]{5}") ? state : "UNCONFIRMED";
    }

    private static long countRows(Connection c, String table) throws SQLException {
        if (!SNAPSHOT_SQL.containsKey(table)) throw new IllegalArgumentException("C06_COUNT_TABLE");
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

    private static final String FK_SELECT = "SELECT k.TABLE_NAME,k.CONSTRAINT_NAME,k.COLUMN_NAME,k.REFERENCED_TABLE_NAME,k.REFERENCED_COLUMN_NAME,r.DELETE_RULE,r.UPDATE_RULE "
            + "FROM information_schema.KEY_COLUMN_USAGE k JOIN information_schema.REFERENTIAL_CONSTRAINTS r "
            + "ON k.CONSTRAINT_SCHEMA=r.CONSTRAINT_SCHEMA AND k.TABLE_NAME=r.TABLE_NAME AND k.CONSTRAINT_NAME=r.CONSTRAINT_NAME "
            + "WHERE k.CONSTRAINT_SCHEMA=DATABASE() AND k.REFERENCED_TABLE_NAME IS NOT NULL AND k.REFERENCED_TABLE_SCHEMA=DATABASE()";

    private enum Default { AUTO, GENERATED, REQUIRED, NULL, ONE, ZERO }
    private record Column(String name, C06DatabaseEntry.Param type, boolean time, Default defaultValue) { }

    // Ordered columns and defaults taken from V001–V005. These expectations do not depend on JDBC observations.
    private static final Map<String, List<Column>> COLUMNS = fixtureColumns("""
        users id:NUMBER:AUTO name:TEXT:REQUIRED name_kana:TEXT:NULL enrollment_start_date:TEXT:REQUIRED enrollment_end_date:TEXT:NULL status:TEXT:REQUIRED version:NUMBER:ONE created_at_epoch_ms:NUMBER:REQUIRED updated_at_epoch_ms:NUMBER:REQUIRED
        staff id:NUMBER:AUTO login_id:TEXT:REQUIRED name:TEXT:REQUIRED password_hash:TEXT:REQUIRED role:TEXT:REQUIRED is_active:NUMBER:REQUIRED must_change_password:NUMBER:ONE failed_login_count:NUMBER:ZERO locked_until_epoch_ms:NUMBER:NULL auth_version:NUMBER:ONE version:NUMBER:ONE created_at_epoch_ms:NUMBER:REQUIRED updated_at_epoch_ms:NUMBER:REQUIRED
        terminals id:NUMBER:AUTO terminal_name:TEXT:REQUIRED token_hash:TEXT:REQUIRED is_active:NUMBER:REQUIRED issued_at_epoch_ms:NUMBER:REQUIRED expires_at_epoch_ms:NUMBER:REQUIRED registered_by_staff_id:NUMBER:REQUIRED revoked_at_epoch_ms:NUMBER:NULL revoked_by_staff_id:NUMBER:NULL version:NUMBER:ONE
        user_schedules id:NUMBER:AUTO user_id:NUMBER:REQUIRED effective_from_date:TEXT:REQUIRED start_time:TIME:NULL end_time:TIME:NULL updated_by_staff_id:NUMBER:REQUIRED version:NUMBER:ONE created_at_epoch_ms:NUMBER:REQUIRED updated_at_epoch_ms:NUMBER:REQUIRED
        daily_schedules id:NUMBER:AUTO user_id:NUMBER:REQUIRED schedule_date:TEXT:REQUIRED start_time:TIME:NULL end_time:TIME:NULL updated_by_staff_id:NUMBER:REQUIRED version:NUMBER:ONE created_at_epoch_ms:NUMBER:REQUIRED updated_at_epoch_ms:NUMBER:REQUIRED
        user_status_history id:NUMBER:AUTO user_id:NUMBER:REQUIRED effective_from_date:TEXT:REQUIRED status:TEXT:REQUIRED enrollment_start_date:TEXT:REQUIRED enrollment_end_date:TEXT:NULL recorded_by_staff_id:NUMBER:REQUIRED recorded_at_epoch_ms:NUMBER:REQUIRED
        attendance id:NUMBER:AUTO user_id:NUMBER:REQUIRED attendance_date:TEXT:REQUIRED attendance_type:TEXT:REQUIRED scheduled_start_time:TIME:NULL scheduled_end_time:TIME:NULL schedule_source:TEXT:REQUIRED actual_start_at_epoch_s:NUMBER:NULL actual_end_at_epoch_s:NUMBER:NULL contact_status:TEXT:NULL start_method:TEXT:NULL end_method:TEXT:NULL note:TEXT:NULL created_by_staff_id:NUMBER:NULL updated_by_staff_id:NUMBER:NULL terminal_id:NUMBER:NULL is_deleted:NUMBER:ZERO deleted_at_epoch_ms:NUMBER:NULL deleted_by_staff_id:NUMBER:NULL version:NUMBER:ONE created_at_epoch_ms:NUMBER:REQUIRED updated_at_epoch_ms:NUMBER:REQUIRED active_slot:NUMBER:GENERATED
        attendance_history id:NUMBER:AUTO attendance_id:NUMBER:REQUIRED operation_type:TEXT:REQUIRED before_data:TEXT:NULL after_data:TEXT:REQUIRED staff_id:NUMBER:REQUIRED reason:TEXT:NULL operated_at_epoch_ms:NUMBER:REQUIRED
        qr_credentials id:NUMBER:AUTO user_id:NUMBER:REQUIRED token_hash:TEXT:REQUIRED issued_at_epoch_ms:NUMBER:REQUIRED issued_by_staff_id:NUMBER:REQUIRED revoked_at_epoch_ms:NUMBER:NULL revoked_by_staff_id:NUMBER:NULL active_slot:NUMBER:GENERATED
        qr_requests request_id:TEXT:REQUIRED terminal_id:NUMBER:REQUIRED request_fingerprint:TEXT:REQUIRED user_id:NUMBER:NULL attendance_id:NUMBER:NULL result_code:TEXT:REQUIRED result_type:TEXT:NULL actual_at_epoch_s:NUMBER:NULL processed_at_epoch_ms:NUMBER:REQUIRED result_snapshot:TEXT:NULL
        qr_scan_state user_id:NUMBER:REQUIRED last_success_at_epoch_ms:NUMBER:REQUIRED
        operation_logs id:NUMBER:AUTO operated_at_epoch_ms:NUMBER:REQUIRED actor_type:TEXT:REQUIRED actor_id:NUMBER:NULL operation_type:TEXT:REQUIRED target_type:TEXT:NULL target_id:TEXT:NULL result:TEXT:REQUIRED reason_code:TEXT:NULL source_address:TEXT:NULL details:TEXT:NULL
        settings key:TEXT:REQUIRED value:TEXT:REQUIRED updated_by_staff_id:NUMBER:REQUIRED version:NUMBER:ONE updated_at_epoch_ms:NUMBER:REQUIRED
        backup_history id:NUMBER:AUTO execution_type:TEXT:REQUIRED executed_by_staff_id:NUMBER:NULL started_at_epoch_ms:NUMBER:REQUIRED finished_at_epoch_ms:NUMBER:NULL file_name:TEXT:NULL file_size:NUMBER:NULL file_hash:TEXT:NULL result:TEXT:REQUIRED integrity_result:TEXT:NULL error_code:TEXT:NULL
        """);

    private static Map<String, List<Column>> fixtureColumns(String specification) {
        var result = new TreeMap<String, List<Column>>();
        specification.lines().forEach(line -> {
            String[] fields = line.split(" ");
            var columns = new ArrayList<Column>();
            for (int i = 1; i < fields.length; i++) {
                String[] column = fields[i].split(":");
                boolean time = "TIME".equals(column[1]);
                columns.add(new Column(column[0], time ? C06DatabaseEntry.Param.TEXT
                        : C06DatabaseEntry.Param.valueOf(column[1]), time, Default.valueOf(column[2])));
            }
            result.put(fields[0], List.copyOf(columns));
        });
        return Collections.unmodifiableMap(result);
    }

    private static final java.util.regex.Pattern INSERT = java.util.regex.Pattern.compile(
            "INSERT INTO `([a-z_]+)` \\(([^)]+)\\) VALUES \\(([?,]+)\\)");
    private static final Map<String, C06DatabaseEntry.Sql> FIXED_SQL = fixedSql();

    private static String insertSql(String table, List<String> names) {
        var schema = COLUMNS.get(table);
        if (schema == null || names.isEmpty() || new HashSet<>(names).size() != names.size()) return null;
        for (String name : names) {
            if (schema.stream().noneMatch(column -> column.name.equals(name) && column.defaultValue != Default.GENERATED)) {
                return null;
            }
        }
        return "INSERT INTO `" + table + "` (" + String.join(",", names.stream().map(name -> "`" + name + "`").toList())
                + ") VALUES (" + String.join(",", Collections.nCopies(names.size(), "?")) + ")";
    }

    static C06DatabaseEntry.Sql approvedSql(String sql, boolean generatedKeys) {
        if (sql == null) return null;
        if (!generatedKeys) return FIXED_SQL.get(sql);
        var matcher = INSERT.matcher(sql);
        if (!matcher.matches()) return null;
        String table = matcher.group(1);
        var names = new ArrayList<String>();
        for (String quoted : matcher.group(2).split(",", -1)) {
            if (quoted.length() < 3 || quoted.charAt(0) != '`' || quoted.charAt(quoted.length() - 1) != '`') return null;
            names.add(quoted.substring(1, quoted.length() - 1));
        }
        if (!sql.equals(insertSql(table, names))) return null;
        return new C06DatabaseEntry.Sql(C06DatabaseEntry.Kind.INSERT, names.stream()
                .map(name -> COLUMNS.get(table).stream().filter(column -> column.name.equals(name))
                        .findFirst().orElseThrow().type).toList());
    }

    static Map<String, C06DatabaseEntry.Sql> approvedFixedSql() { return FIXED_SQL; }

    private static Map<String, C06DatabaseEntry.Sql> fixedSql() {
        var result = new HashMap<String, C06DatabaseEntry.Sql>();
        var query = C06DatabaseEntry.Kind.SELECT;
        var update = C06DatabaseEntry.Kind.UPDATE;
        var numeric = C06DatabaseEntry.Param.NUMBER;
        var text = C06DatabaseEntry.Param.TEXT;
        SNAPSHOT_SQL.forEach((table, snapshot) -> {
            result.put(snapshot, new C06DatabaseEntry.Sql(query, List.of()));
            result.put("SELECT COUNT(*) FROM `" + table + "`", new C06DatabaseEntry.Sql(query, List.of()));
        });
        for (String table : List.of("users", "staff", "terminals", "attendance")) {
            result.put("SELECT COUNT(*) FROM `" + table + "` WHERE id=-1", new C06DatabaseEntry.Sql(query, List.of()));
        }
        for (String sql : List.of("SELECT CONNECTION_ID()", "SELECT @@session.innodb_lock_wait_timeout", FK_SELECT,
                "SELECT COUNT(*) FROM users WHERE id=-1", "SELECT COUNT(*) FROM staff WHERE id=-1",
                "SELECT COUNT(*) FROM attendance WHERE id=-1")) {
            result.put(sql, new C06DatabaseEntry.Sql(query, List.of()));
        }
        for (String sql : List.of("SELECT user_id FROM attendance WHERE id=?", "SELECT COUNT(*) FROM staff WHERE id=?",
                "SELECT COUNT(*) FROM attendance WHERE user_id=?", "SELECT COUNT(*) FROM attendance WHERE user_id=? AND active_slot IS NULL",
                "SELECT COUNT(*) FROM attendance WHERE user_id=? AND active_slot=1", "SELECT COUNT(*) FROM qr_credentials WHERE user_id=? AND active_slot IS NULL",
                "SELECT COUNT(*) FROM qr_credentials WHERE user_id=? AND active_slot=1",
                "SELECT COUNT(*) FROM users WHERE id=?", "SELECT version FROM users WHERE id=?")) {
            result.put(sql, new C06DatabaseEntry.Sql(query, List.of(numeric)));
        }
        result.put("SELECT COUNT(*) FROM users WHERE id=? AND name=? AND status='ACTIVE' AND version=1",
                new C06DatabaseEntry.Sql(query, List.of(numeric, text)));
        result.put("UPDATE users SET id=-1 WHERE id=?", new C06DatabaseEntry.Sql(update, List.of(numeric)));
        result.put("UPDATE attendance SET is_deleted=0,deleted_at_epoch_ms=NULL,deleted_by_staff_id=NULL WHERE id=?",
                new C06DatabaseEntry.Sql(update, List.of(numeric)));
        result.put("UPDATE users SET version=version+1,name=? WHERE id=?",
                new C06DatabaseEntry.Sql(update, List.of(text, numeric)));
        result.put("UPDATE attendance SET version=version+1,actual_end_at_epoch_s=?,end_method='MANUAL' WHERE id=?",
                new C06DatabaseEntry.Sql(update, List.of(numeric, numeric)));
        return Map.copyOf(result);
    }

    private static final Map<String, String> C07_INSERTS = Map.of(
            insertSql("users", List.of("name", "enrollment_start_date", "status", "created_at_epoch_ms",
                    "updated_at_epoch_ms")), "users",
            insertSql("staff", List.of("login_id", "name", "password_hash", "role", "is_active", "created_at_epoch_ms",
                    "updated_at_epoch_ms")), "staff",
            insertSql("attendance", List.of("user_id", "attendance_date", "attendance_type", "schedule_source",
                    "actual_start_at_epoch_s", "start_method", "created_at_epoch_ms", "updated_at_epoch_ms")), "attendance",
            insertSql("attendance_history", List.of("attendance_id", "operation_type", "after_data", "staff_id",
                    "operated_at_epoch_ms")), "attendance_history");

    static C06DatabaseEntry.Sql c07Sql(String sql, boolean generatedKeys) {
        if (sql == null) return null;
        if (generatedKeys) return C07_INSERTS.containsKey(sql) ? approvedSql(sql, true) : null;
        if (SNAPSHOT_SQL.containsValue(sql) || COLUMNS.keySet().stream().anyMatch(table ->
                sql.equals("SELECT COUNT(*) FROM `" + table + "`"))
                || Set.of("SELECT CONNECTION_ID()", "SELECT @@session.innodb_lock_wait_timeout",
                        C07DatabaseEntry.VERSION).contains(sql)) return approvedSql(sql, false);
        var number = C06DatabaseEntry.Param.NUMBER;
        return switch (sql) {
            case C07DatabaseEntry.OPTIMISTIC_UPDATE, C07DatabaseEntry.LOCK_UPDATE ->
                    new C06DatabaseEntry.Sql(C06DatabaseEntry.Kind.UPDATE, List.of(number));
            case C07DatabaseEntry.USER_LOCK, C07DatabaseEntry.CREATE_HISTORY ->
                    new C06DatabaseEntry.Sql(C06DatabaseEntry.Kind.SELECT, List.of(number));
            case C07DatabaseEntry.ACTIVE_ATTENDANCE ->
                    new C06DatabaseEntry.Sql(C06DatabaseEntry.Kind.SELECT, List.of(number, C06DatabaseEntry.Param.TEXT));
            default -> null;
        };
    }

    static String c07InsertTable(String sql) { return C07_INSERTS.get(sql); }

    static boolean isC06RetainedId(String table, long id) {
        return C06_IDS.getOrDefault(table, Set.of()).contains(id);
    }

    static String c07AttendanceDay() { return DAY; }

    private static Map<String, Object> c07FixtureRow(String table, String runId, String caseId, long firstUser,
            long attendanceId, long staffId) {
        String label = runId + "-" + caseId;
        return switch (table) {
            case "users" -> change(user(), "name", label + (firstUser == 0 ? "-primary" : "-other"));
            case "staff" -> change(staff(), "login_id", "c07-" + java.util.UUID.nameUUIDFromBytes(
                    label.getBytes(java.nio.charset.StandardCharsets.UTF_8)), "name", label);
            case "attendance" -> attendance(firstUser);
            case "attendance_history" -> history(attendanceId, staffId);
            default -> throw new IllegalArgumentException("C07_FIXTURE_TABLE");
        };
    }

    static List<Object> c07InsertValues(String table, String runId, String caseId, long user,
            long attendance, long staff) {
        return List.copyOf(c07FixtureRow(table, runId, caseId, user, attendance, staff).values());
    }

    void checkC07Retained(int completed) throws SQLException {
        try (Connection connection = openApprovedConnection()) {
            for (String table : COLUMNS.keySet().stream().sorted().toList()) {
                long expected = switch (table) {
                    case "users" -> 5L + 2L * completed;
                    case "staff" -> 2L + completed;
                    case "attendance" -> completed >= 2 ? 2L : 1L;
                    case "attendance_history" -> completed >= 2 ? 1L : 0L;
                    default -> 0L;
                };
                long actual = countRows(connection, table);
                session.emit("TABLE=" + table + " COUNT_EXPECTED=" + expected + " COUNT_ACTUAL=" + actual);
                assertEquals(expected, actual, "C07_RETAINED_COUNTS");
            }
            var observed = new LinkedHashMap<String, String>();
            for (String table : List.of("users", "staff", "attendance")) {
                observed.put(table, state(connection, table, C06_IDS.get(table)));
                session.emit("TABLE=" + table + " C06_RETAINED_SHA256=" + observed.get(table));
            }
            if (completed == 0) c06Retained = Map.copyOf(observed);
            else assertEquals(c06Retained, observed, "C07_C06_RETAINED_CHANGED");
        }
    }

    void checkRetained(boolean after) throws SQLException {
        try (Connection connection = openApprovedConnection()) {
            for (String table : COLUMNS.keySet()) {
                long expected = after ? switch (table) {
                    case "users" -> 5;
                    case "staff" -> 2;
                    case "attendance" -> 1;
                    default -> 0;
                } : 0;
                long actual = countRows(connection, table);
                session.emit("TABLE=" + table + " COUNT_EXPECTED=" + expected + " COUNT_ACTUAL=" + actual);
                assertEquals(expected, actual, "C06_RETAINED_COUNTS");
            }
        }
    }
    private static String state(Connection c,String table) throws SQLException {
        return state(c, table, Set.of());
    }

    private static String state(Connection c, String table, Set<Long> retained) throws SQLException {
        String sql=SNAPSHOT_SQL.get(table);
        if(sql==null) throw new IllegalArgumentException("SNAPSHOT_TABLE_NOT_ALLOWED");
        try {
            var digest=java.security.MessageDigest.getInstance("SHA-256");
            try (PreparedStatement ps=c.prepareStatement(sql)) {
                ps.setQueryTimeout(5);
                try(ResultSet rs=ps.executeQuery()) {
                    int n=rs.getMetaData().getColumnCount();
                    var matched = new HashSet<Long>();
                    if (!retained.isEmpty()) assertEquals(COLUMNS.get(table).size(), n, "C07_SNAPSHOT_COLUMNS");
                    while(rs.next()) {
                        if (!retained.isEmpty()) {
                            long id = rs.getLong(1);
                            if (!retained.contains(id)) continue;
                            assertTrue(matched.add(id), "C07_DUPLICATE_RETAINED_ID");
                        }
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
                    assertEquals(retained, matched, "C07_RETAINED_ID_SET");
                }
            }
            return java.util.HexFormat.of().formatHex(digest.digest());
        } catch(java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException("SNAPSHOT_HASH_UNAVAILABLE"); }
    }

    // Table counts assume the separately approved exclusive test schema and session policy in C.
    // Check before savepoint rollback too: rollback alone must not hide unexpected row changes.
    private void rejectEvidence(Connection c, String label, String table,
            String expectedConstraint, SqlAction action, int... codes) throws SQLException {
        long before = countRows(c, table);
        String beforeState = state(c, table);
        Savepoint sp = c.setSavepoint();
        try {
            var constraints = Set.of(expectedConstraint.split("\\|"));
            var expectation = new C06DatabaseEntry.Rejection(constraints, codes);
            SQLException ex = assertThrows(SQLException.class, () -> session.withExpected(constraints, codes, action),
                    "C06_EXPECTED_REJECTION");
            String state = safeState(ex);
            String observed = observedConstraint(ex);
            assertTrue(expectation.matches(state, ex.getErrorCode(), observed), "C06_REJECTION_MISMATCH");
            long after = countRows(c, table);
            session.emit("CASE=" + label + " TABLE=" + table + " CODE=" + ex.getErrorCode() + " SQLSTATE=" + state
                    + " EXPECTED_CONSTRAINT=" + expectedConstraint + " OBSERVED_CONSTRAINT=" + observed
                    + " ROWS_BEFORE=" + before + " ROWS_AFTER_REJECT=" + after + " STATE_SHA256=" + beforeState);
            assertEquals(before, after, "Rejected statement changed row count: " + label);
            assertTrue(beforeState.equals(state(c, table)), "Rejected row state changed: " + label);
        } catch (SQLException | RuntimeException | AssertionError failure) {
            session.stop(false);
            throw failure;
        } finally {
            c.rollback(sp);
            if (!session.stopped()) {
                c.releaseSavepoint(sp);
                long restored = countRows(c, table);
                assertEquals(before, restored, "Savepoint row count mismatch: " + label);
                assertTrue(beforeState.equals(state(c, table)), "Savepoint row state changed: " + label);
                session.emit("CASE=" + label + " ROWS_AFTER_SAVEPOINT_ROLLBACK=" + restored + " STATE_SHA256=" + beforeState);
            }
        }
    }

    private void invalidNamed(Connection c, String label, String table,
            Map<String,Object> values, String expectedConstraint, int... codes) throws SQLException {
        rejectEvidence(c, label, table, expectedConstraint, () -> insert(c, table, values), codes);
    }

    private void valid(Connection c, String table, Map<String,Object> values) throws SQLException {
        String label=StackWalker.getInstance().walk(frames->frames.skip(1).findFirst().map(f->f.getMethodName()+"_L"+f.getLineNumber()+"_"+table).orElseThrow());
        long before = countRows(c, table);
        String beforeState = state(c, table);
        Savepoint sp = c.setSavepoint();
        try {
            long id = insert(c, table, values);
            long after = countRows(c, table);
            assertEquals(before + 1, after);
            var expected = expectedRow(table, values, id);
            checkCompleteRow(c, table, expected);
            session.emit("CASE=" + label + " ROWS_BEFORE=" + before + " ROWS_AFTER_INSERT=" + after
                    + " EXPECTED_FULL_ROW=PASS STATE_SHA256=" + state(c, table));
            if (keyCoverage.add(table)) verifyRequiredAndPrimary(c, table, values, expected.getFirst());
        } catch (SQLException | RuntimeException | AssertionError failure) {
            session.stop(false);
            throw failure;
        } finally {
            c.rollback(sp);
            if (!session.stopped()) {
                c.releaseSavepoint(sp);
                assertEquals(before, countRows(c, table));
                assertTrue(beforeState.equals(state(c, table)), "Valid case rollback row state");
            }
        }
    }

    static List<String> expectedRow(String table, Map<String,Object> values, long generatedId) {
        var columns = COLUMNS.get(table);
        var result = new ArrayList<String>();
        for (Column column : columns) {
            String value;
            if (values.containsKey(column.name)) {
                value = Objects.toString(values.get(column.name), null);
                if (column.time && value != null && value.indexOf('.') >= 0) {
                    // TIME(0) truncates fractional seconds with the fixed modes used by this suite.
                    value = value.substring(0, value.indexOf('.'));
                }
            } else {
                value = switch (column.defaultValue) {
                    case AUTO -> {
                        if (generatedId <= 0) throw new AssertionError("C06_GENERATED_KEY_REQUIRED");
                        yield Long.toString(generatedId);
                    }
                    case ONE -> "1";
                    case ZERO -> "0";
                    case NULL -> null;
                    case REQUIRED -> throw new AssertionError("C06_FIXTURE_REQUIRED_COLUMN");
                    case GENERATED -> "attendance".equals(table)
                            ? "0".equals(Objects.toString(values.getOrDefault("is_deleted", 0))) ? "1" : null
                            : values.get("revoked_at_epoch_ms") == null ? "1" : null;
                };
            }
            result.add(value);
        }
        return result;
    }

    static void checkCompleteRow(Connection c, String table, List<String> expected) throws SQLException {
        try (var statement = c.prepareStatement(SNAPSHOT_SQL.get(table)); var rows = statement.executeQuery()) {
            assertEquals(expected.size(), rows.getMetaData().getColumnCount(), "C06_ALL_COLUMNS");
            int matching = 0;
            while (rows.next()) {
                if (Objects.equals(expected.getFirst(), rows.getString(1))) {
                    matching++;
                    for (int index = 0; index < expected.size(); index++) {
                        assertTrue(Objects.equals(expected.get(index), rows.getString(index + 1)),
                                "C06_FULL_ROW_MISMATCH_" + COLUMNS.get(table).get(index).name);
                    }
                }
            }
            assertEquals(1, matching, "C06_FIXTURE_KEY");
        }
    }

    private void verifyRequiredAndPrimary(Connection c, String table, Map<String,Object> original, String key)
            throws SQLException {
        var columns = COLUMNS.get(table);
        var primary = columns.getFirst();
        var isolated = new LinkedHashMap<>(original);
        // For each secondary UNIQUE, choose a different key before testing the PRIMARY.
        switch (table) {
            case "staff" -> isolated.put("login_id", "c06-" + token());
            case "terminals" -> isolated.put("token_hash", hash());
            case "user_schedules" -> isolated.put("effective_from_date", "2027-01-15");
            case "daily_schedules" -> isolated.put("schedule_date", "2027-01-15");
            case "attendance" -> isolated.put("attendance_date", "2027-01-15");
            case "qr_credentials" -> {
                isolated.put("token_hash", hash());
                isolated.put("revoked_at_epoch_ms", NOW);
                isolated.put("revoked_by_staff_id", original.get("issued_by_staff_id"));
            }
            default -> { }
        }
        Object primaryValue = primary.type == C06DatabaseEntry.Param.NUMBER ? Long.valueOf(key) : key;
        invalidNamed(c, "T09_PK_" + table, table, change(isolated, primary.name, primaryValue), "PRIMARY", 1062);
        for (Column column : columns) {
            if (Set.of(Default.REQUIRED, Default.ONE, Default.ZERO).contains(column.defaultValue)) {
                invalidNamed(c, "T09_REQUIRED_" + table + "_" + column.name, table,
                        change(isolated, column.name, null), "N/A", 1048);
            }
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
            String childState = state(c, "attendance");
            rejectEvidence(c, "T08_PARENT_RESTRICT", "users", "fk_attendance_user_id", () -> update(c,"UPDATE users SET id=-1 WHERE id=?",u),1451);
            assertEquals(u,scalar(c,"SELECT user_id FROM attendance WHERE id=?",a));
            assertTrue(childState.equals(state(c, "attendance")), "C06_RESTRICT_CHILD_STATE");
            session.emit("CASE=T08_PARENT_RESTRICT CHILD_STATE_SHA256=" + childState);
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
            try(PreparedStatement ps=c.prepareStatement(FK_SELECT)) {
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
            // An unknown type can satisfy neither branch of the actual-shape predicate.
            invalidNamed(c,"t09_attendance_01","attendance",change(b,"attendance_type","UNKNOWN"),
                    "chk_attendance_attendance_type|chk_attendance_actual_shape",4025);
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
            invalidNamed(c,"t09_attendance_history_01","attendance_history",change(b,"operation_type","BAD","before_data",JSON),
                    "chk_attendance_history_operation_type",4025);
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
            invalidNamed(c,"t09_qr_requests_03","qr_requests",change(b,"result_type","BAD","user_id",u,
                    "attendance_id",a,"actual_at_epoch_s",NOW/1000,"result_snapshot",JSON),"chk_qr_requests_result_type",4025);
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
    private record Fixture(long u, long other, long staffId, long attendanceId) { }

    static long connectionId(Connection c) throws SQLException {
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
        return fixture(withAttendance, null);
    }

    private Fixture fixture(boolean withAttendance, String c07Case) throws SQLException {
        try (Connection c = c07Case == null ? openApprovedConnection() : session.openFixture()) {
            begin(c);
            try {
                long u = insert(c, "users", c07Case == null ? change(user(), "name", "Synthetic " + runId)
                        : c07FixtureRow("users", runId, c07Case, 0, 0, 0));
                long other = insert(c, "users", c07Case == null ? user()
                        : c07FixtureRow("users", runId, c07Case, u, 0, 0));
                long s = insert(c, "staff", c07Case == null ? staff()
                        : c07FixtureRow("staff", runId, c07Case, u, 0, 0));
                long a=withAttendance ? insert(c,"attendance",attendance(u)) : 0L;
                if (c07Case == null) {
                    System.out.printf("RUN_ID=%s FIXTURE_COMMIT_PLANNED=%d,%d,%d,%d%n",runId,u,other,s,a);
                } else {
                    session.emit("CASE_ID=" + c07Case + " FIXTURE_COMMIT_PLANNED=" + u + "," + other + "," + s);
                }
                c.commit();
                if (c07Case == null) {
                    System.out.printf("RUN_ID=%s FIXTURE_USER=%d OTHER_USER=%d STAFF=%d ATTENDANCE=%d RETAINED=Yes%n",
                            runId,u,other,s,a);
                }
                return new Fixture(u,other,s,a);
            } catch (SQLException | RuntimeException | Error ex) {
                if (session != null) session.stop(false);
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
        long elapsed = (System.nanoTime() - start) / 1_000_000;
        if (session != null && session.c07()) session.emit("CASE=" + id + " TX_RESULT=" + result + " ELAPSED_MS=" + elapsed);
        else System.out.printf("RUN_ID=%s CASE=%s TX_RESULT=%s ELAPSED_MS=%d%n", runId, id, result, elapsed);
    }
    private static void await(java.util.concurrent.CountDownLatch latch)
            throws InterruptedException, java.util.concurrent.TimeoutException {
        if (!latch.await(5,java.util.concurrent.TimeUnit.SECONDS)) throw new java.util.concurrent.TimeoutException("BARRIER_TIMEOUT");
    }
    private static <T> T done(java.util.concurrent.Future<T> f) throws Exception {
        return f.get(15,java.util.concurrent.TimeUnit.SECONDS);
    }
    private C07DatabaseEntry.Scope requireC07(String id) throws SQLException {
        if (session == null || !session.c07()) throw new IllegalStateException("C06_CASE_NOT_APPROVED");
        var scope = session.c07Scope();
        scope.requireCase(id);
        return scope;
    }

    private void stopC07(Throwable failure) {
        session.stop(failure instanceof java.util.concurrent.TimeoutException
                || failure instanceof InterruptedException && !session.stopped());
    }
    @Test @org.junit.jupiter.api.Timeout(30)
    void t14CommitAcrossConnections() throws SQLException {
        requireC06Case();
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
            } catch (SQLException | RuntimeException | AssertionError failure) {
                session.stop(false);
                throw failure;
            } finally { try { a.rollback(); } finally { b.rollback(); } }
        }
    }
    @Test @org.junit.jupiter.api.Timeout(30)
    void t15FullRollback() throws SQLException {
        requireC06Case();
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
            } catch (SQLException | RuntimeException | AssertionError failure) {
                session.stop(false);
                throw failure;
            } finally { try { a.rollback(); } finally { b.rollback(); } }
        }
    }
    @Test @org.junit.jupiter.api.Timeout(30)
    void t16AtomicHistoryFullRollback() throws SQLException {
        requireC06Case();
        long start=System.nanoTime(); Fixture f=fixture(true);
        try (Connection a=openApprovedConnection(); Connection b=openApprovedConnection()) {
            distinct(a,b); begin(a); begin(b);
            try {
                var before=state(b,"attendance"); var histories=state(b,"attendance_history"); b.rollback();
                assertEquals(1,update(a,"UPDATE attendance SET version=version+1,actual_end_at_epoch_s=?,end_method='MANUAL' WHERE id=?",NOW/1000,f.attendanceId()));
                invalidNamed(a,"T16_HISTORY_CHECK","attendance_history",
                        change(history(f.attendanceId(),f.staffId()),"after_data","{"),"chk_attendance_history_after_json",4025);
                assertEquals(0L,scalar(a,"SELECT COUNT(*) FROM staff WHERE id=-1"));
                invalidNamed(a,"T16_HISTORY_FK","attendance_history",
                        history(f.attendanceId(), -1L),"fk_attendance_history_staff_id",1452);
                a.rollback();
                assertEquals(before,state(b,"attendance"),"Attendance full rollback");
                assertEquals(histories,state(b,"attendance_history"),"History full rollback");
                txEvidence("T16","FULL_ROLLBACK_VERIFIED",start);
            } catch (SQLException | RuntimeException | AssertionError failure) {
                session.stop(false);
                throw failure;
            } finally { try { a.rollback(); } finally { b.rollback(); } }
        }
    }
    @Test @org.junit.jupiter.api.Timeout(30)
    void t17OptimisticLock() throws Exception {
        String caseId = "t17OptimisticLock";
        var scope = requireC07(caseId);
        long start = System.nanoTime();
        Fixture f = fixture(false, caseId);
        var read = new java.util.concurrent.CountDownLatch(1);
        var committed = new java.util.concurrent.CountDownLatch(1);
        try (Connection a = openApprovedConnection()) {
            begin(a);
            long aid = connectionId(a);
            try {
                assertVersion(a, f.u(), 1);
                checkCompleteRow(a, "users", expectedRow("users", c07FixtureRow("users", runId, caseId, 0, 0, 0), f.u()));
                var future = scope.submit(C07DatabaseEntry.Role.PEER, () -> {
                    try (Connection b = openApprovedConnection()) {
                        begin(b);
                        try {
                            assertTrue(aid != connectionId(b));
                            assertVersion(b, f.u(), 1);
                            read.countDown();
                            await(committed);
                            return update(b, C07DatabaseEntry.OPTIMISTIC_UPDATE, f.u());
                        } catch (Exception | AssertionError failure) {
                            stopC07(failure);
                            throw failure;
                        } finally {
                            b.rollback();
                        }
                    }
                });
                await(read);
                assertEquals(1, update(a, C07DatabaseEntry.OPTIMISTIC_UPDATE, f.u()));
                a.commit();
                committed.countDown();
                assertEquals(0, done(future).intValue());
                assertVersion(a, f.u(), 2);
                try (Connection observer = openApprovedConnection()) {
                    distinct(a, observer);
                    assertVersion(observer, f.u(), 2);
                    var expected = c07FixtureRow("users", runId, caseId, 0, 0, 0);
                    expected.put("version", 2);
                    checkCompleteRow(observer, "users", expectedRow("users", expected, f.u()));
                    session.emit("CASE_ID=" + caseId + " WINNER_ROWS=1 LOSER_ROWS=0 VERSION=2 ALL_COLUMNS=PASS");
                }
                txEvidence("T17", "ONE_WINNER", start);
            } catch (Exception | AssertionError failure) {
                stopC07(failure);
                throw failure;
            } finally {
                try { a.rollback(); } finally { committed.countDown(); }
            }
        }
    }

    @Test @org.junit.jupiter.api.Timeout(30)
    void t18RowLockAndRegistration() throws Exception {
        String caseId = "t18RowLockAndRegistration";
        var scope = requireC07(caseId);
        long start = System.nanoTime();
        Fixture f = fixture(false, caseId);
        try (Connection a = openApprovedConnection()) {
            begin(a);
            long aid = connectionId(a);
            try {
                lockUser(a, f.u());
                assertEquals(0L, scalar(a, C07DatabaseEntry.ACTIVE_ATTENDANCE, f.u(), DAY));
                var future = scope.submit(C07DatabaseEntry.Role.PEER, () -> {
                    try (Connection b = openApprovedConnection()) {
                        begin(b);
                        try {
                            assertTrue(aid != connectionId(b));
                            lockUser(b, f.other());
                            b.rollback();
                            session.emit("CASE_ID=" + caseId + " DISTINCT_USER_LOCK=PASS");
                            long waitStart = System.nanoTime();
                            lockUser(b, f.u());
                            long found = scalar(b, C07DatabaseEntry.ACTIVE_ATTENDANCE, f.u(), DAY);
                            session.emit("CASE_ID=" + caseId + " LOCK_CALL_MS=" + (System.nanoTime() - waitStart) / 1_000_000
                                    + " PEER_ACTIVE=" + found);
                            return found;
                        } catch (Exception | AssertionError failure) {
                            stopC07(failure);
                            throw failure;
                        } finally {
                            b.rollback();
                        }
                    }
                });
                scope.awaitLockCall();
                observeIncomplete(future);
                session.emit("CASE_ID=" + caseId + " PEER_INCOMPLETE_BEFORE_COMMIT_MS=100");
                var attendance = attendance(f.u());
                long id = insert(a, "attendance", attendance);
                var history = history(id, f.staffId());
                long historyId = insert(a, "attendance_history", history);
                a.commit();
                assertEquals(1L, done(future).longValue());
                assertEquals(1L, scalar(a, C07DatabaseEntry.ACTIVE_ATTENDANCE, f.u(), DAY));
                assertEquals(1L, scalar(a, C07DatabaseEntry.CREATE_HISTORY, id));
                checkCompleteRow(a, "attendance", expectedRow("attendance", attendance, id));
                checkCompleteRow(a, "attendance_history", expectedRow("attendance_history", history, historyId));
                session.emit("CASE_ID=" + caseId + " WINNER_ACTIVE=1 CREATE_HISTORY=1 ALL_COLUMNS=PASS");
                txEvidence("T18", "ONE_REGISTRATION", start);
            } catch (Exception | AssertionError failure) {
                stopC07(failure);
                throw failure;
            } finally {
                a.rollback();
            }
        }
    }

    static void observeIncomplete(java.util.concurrent.Future<?> future) throws Exception {
        try {
            future.get(100, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException expected) {
            return;
        }
        throw new AssertionError("C07_PEER_COMPLETED_BEFORE_COMMIT");
    }

    @Test @org.junit.jupiter.api.Timeout(30)
    void t19LockTimeout() throws Exception {
        String caseId = "t19LockTimeout";
        var scope = requireC07(caseId);
        long start = System.nanoTime();
        Fixture f = fixture(false, caseId);
        try (Connection a = openApprovedConnection()) {
            begin(a);
            long aid = connectionId(a);
            try {
                var before = state(a, "users");
                a.rollback();
                lockUser(a, f.u());
                var future = scope.submit(C07DatabaseEntry.Role.PEER, () -> {
                    try (Connection b = openApprovedConnection()) {
                        begin(b);
                        try {
                            assertTrue(aid != connectionId(b));
                            assertEquals(1, update(b, C07DatabaseEntry.LOCK_UPDATE, f.other()));
                            long waiting = System.nanoTime();
                            SQLException ex = assertThrows(SQLException.class, () -> lockUser(b, f.u()));
                            assertEquals(1205, ex.getErrorCode());
                            assertEquals("HY000", safeState(ex), "Timeout SQLState");
                            session.emit("CASE_ID=" + caseId + " WAIT_MS=" + (System.nanoTime() - waiting) / 1_000_000);
                        } catch (Exception | AssertionError failure) {
                            stopC07(failure);
                            throw failure;
                        } finally {
                            b.rollback();
                        }
                        return true;
                    }
                });
                assertTrue(done(future));
                a.rollback();
                try (Connection observer = openApprovedConnection()) {
                    distinct(a, observer);
                    begin(observer);
                    try {
                        var after = state(observer, "users");
                        assertEquals(before, after, "Timeout full rollback");
                        session.emit("CASE_ID=" + caseId + " USERS_STATE_SHA256=" + after + " UNCHANGED=PASS");
                    } catch (Exception | AssertionError failure) {
                        stopC07(failure);
                        throw failure;
                    } finally {
                        observer.rollback();
                    }
                }
                txEvidence("T19_TIMEOUT", "FULL_ROLLBACK_NO_RETRY", start);
            } catch (Exception | AssertionError failure) {
                stopC07(failure);
                throw failure;
            } finally {
                a.rollback();
            }
        }
    }

    private int deadlockWorker(long first, long second, java.util.concurrent.CountDownLatch barrier,
            java.util.concurrent.ConcurrentLinkedQueue<Long> ids) throws Exception {
        try (Connection c = openApprovedConnection()) {
            begin(c);
            try {
                ids.add(connectionId(c));
                assertEquals(1, update(c, C07DatabaseEntry.LOCK_UPDATE, first));
                barrier.countDown();
                await(barrier);
                long waiting = System.nanoTime();
                try {
                    lockUser(c, second);
                    return 0;
                } catch (SQLException ex) {
                    assertEquals(1213, ex.getErrorCode());
                    assertEquals("40001", safeState(ex), "Deadlock SQLState");
                    return ex.getErrorCode();
                } finally {
                    session.emit("CASE_ID=t19Deadlock LOCK_CALL_MS=" + (System.nanoTime() - waiting) / 1_000_000);
                }
            } catch (Exception | AssertionError failure) {
                stopC07(failure);
                throw failure;
            } finally {
                c.rollback();
            }
        }
    }

    @Test @org.junit.jupiter.api.Timeout(30)
    void t19Deadlock() throws Exception {
        String caseId = "t19Deadlock";
        var scope = requireC07(caseId);
        long start = System.nanoTime();
        Fixture f = fixture(false, caseId);
        var barrier = new java.util.concurrent.CountDownLatch(2);
        var ids = new java.util.concurrent.ConcurrentLinkedQueue<Long>();
        try (Connection observer = openApprovedConnection()) {
            begin(observer);
            try {
                var before = state(observer, "users");
                observer.rollback();
                var a = scope.submit(C07DatabaseEntry.Role.DEADLOCK_A, () -> deadlockWorker(f.u(), f.other(), barrier, ids));
                var b = scope.submit(C07DatabaseEntry.Role.DEADLOCK_B, () -> deadlockWorker(f.other(), f.u(), barrier, ids));
                int x = done(a), y = done(b);
                assertTrue((x == 1213 && y == 0) || (x == 0 && y == 1213));
                assertEquals(2, Set.copyOf(ids).size());
                assertTrue(!ids.contains(connectionId(observer)));
                var after = state(observer, "users");
                assertEquals(before, after, "Deadlock full rollback");
                session.emit("CASE_ID=" + caseId + " USERS_STATE_SHA256=" + after + " UNCHANGED=PASS");
                txEvidence("T19_DEADLOCK", "FULL_ROLLBACK_NO_RETRY", start);
            } catch (Exception | AssertionError failure) {
                stopC07(failure);
                throw failure;
            } finally {
                observer.rollback();
            }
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
            // An end without a start violates both the shape and the ordering constraints.
            String endWithoutStart = "chk_attendance_actual_shape|chk_attendance_actual_order";
            invalidNamed(c,"T09_ABSENT_END","attendance",change(absent,"actual_end_at_epoch_s",NOW/1000),endWithoutStart,4025);
            invalidNamed(c,"T09_END_ONLY","attendance",change(b,"actual_start_at_epoch_s",null,"start_method",null,"actual_end_at_epoch_s",NOW/1000,"end_method","MANUAL"),endWithoutStart,4025);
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
            invalidNamed(c,"T09_DELETE_FLAG","attendance",change(b,"is_deleted",2),
                    "chk_attendance_is_deleted|chk_attendance_delete_fields",4025);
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
            valid(c,"users",change(urow,"name","Synthetic trailing "));
            var stRow=staff();
            // Strict conversion may reject at character conversion or at the CHECK; silent acceptance fails.
            invalidNamed(c,"T10_LOGIN_NON_ASCII","staff",change(stRow,"login_id","it-\u3042"),"chk_staff_login_id",1366,4025);
            long u=insert(c,"users",urow), st=insert(c,"staff",stRow);
            var terminalRow=terminal(st);
            valid(c,"terminals",change(terminalRow,"token_hash","a".repeat(64)));
            invalidNamed(c,"T10_TERMINAL_HASH_63","terminals",change(terminalRow,"token_hash","a".repeat(63)),"chk_terminals_token_hash",4025);
            invalidNamed(c,"T10_TERMINAL_HASH_65","terminals",change(terminalRow,"token_hash","a".repeat(65)),"N/A",1406);
            invalidNamed(c,"T10_TERMINAL_HASH_UPPER","terminals",change(terminalRow,"token_hash","A".repeat(64)),"chk_terminals_token_hash",4025);
            var qrRow=qr(u,st);
            valid(c,"qr_credentials",change(qrRow,"token_hash","b".repeat(64)));
            invalidNamed(c,"T10_QR_HASH_UPPER","qr_credentials",change(qrRow,"token_hash","B".repeat(64)),"chk_qr_credentials_token_hash",4025);
            invalidNamed(c,"T10_QR_HASH_NON_ASCII","qr_credentials",change(qrRow,"token_hash","b".repeat(63)+"\u3042"),"chk_qr_credentials_token_hash",1366,4025);
            var att=attendance(u);
            // Database TIME(0) representation check; Service-level acceptance is a separate concern.
            valid(c,"attendance",change(att,"schedule_source","BASE","scheduled_start_time","23:59:00.999999"));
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
