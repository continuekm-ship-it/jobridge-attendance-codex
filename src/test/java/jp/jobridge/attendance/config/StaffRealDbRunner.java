package jp.jobridge.attendance.config;

import java.io.Console;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import java.util.function.Consumer;

/**
 * QR-IMPL08 manual entry for the dedicated staff-management (APP07 W07B-E) real-DB test schema (127.0.0.1:3307 only).
 * Source-level gate: closed in this delivery. It is opened only by a separately approved 12/22 file replacement.
 * Operator input: 2 hidden passwords (admin, app) and 2 short typed words (APPLY for DDL, GRANT for privileges).
 * Evidence lines contain no secret, token or SQL parameter.
 */
public final class StaffRealDbRunner {
    static final String URL = "jdbc:mariadb://127.0.0.1:3307/jobridge_attendance_staff_it";
    static final String ADMIN = "jobridge_staff_it_admin", APP = "jobridge_staff_it_app";
    static final List<String> MIGRATIONS = List.of("V001__create_master_tables.sql", "V002__create_schedule_tables.sql",
            "V003__create_attendance_tables.sql", "V004__create_qr_tables.sql", "V005__create_operation_tables.sql");
    static final Path APP_GRANTS = Path.of("docs/real-db/staff_it_app_grant_draft.sql");

    private StaffRealDbRunner() { }

    enum Result { PASS, GATE_CLOSED, CONSOLE_REQUIRED, ARGUMENTS, TARGET, PASSWORD_REQUIRED, NOT_CONFIRMED, FIXTURE_TARGET_NOT_EMPTY, STOPPED }

    interface Terminal { String line(String prompt); char[] password(String prompt); }

    // This source-level gate has no command-line, property, environment, or approval-phrase override.
    private static boolean executionApproved() { return false; }

    public static void main(String[] args) {
        Console console = System.console();
        Terminal t = console == null ? null : new Terminal() {
            public String line(String p) { return console.readLine("%s", p); }
            public char[] password(String p) { return console.readPassword("%s", p); }
        };
        Result r = run(args, t, URL, executionApproved(), System.out::println);
        System.out.println("STAFFIT_RESULT=" + r);
        if (r != Result.PASS) System.exit(1);
    }

    static Result run(String[] args, Terminal t, String url, boolean approved, Consumer<String> ev) {
        if (!Arrays.equals(args, new String[] {"--staff-it"})) return Result.ARGUMENTS;
        if (!approved) return Result.GATE_CLOSED;
        if (t == null) return Result.CONSOLE_REQUIRED;
        char[] admin = null, app = null;
        try {
            if (!url.startsWith("jdbc:mariadb://127.0.0.1:") || !url.endsWith("/jobridge_attendance_staff_it")) return Result.TARGET;
            admin = t.password("STAFF-IT admin password: ");
            if (admin == null || admin.length == 0) return Result.PASSWORD_REQUIRED;
            try (Connection a = DriverManager.getConnection(url, ADMIN, new String(admin))) {
                a.setAutoCommit(true);
                ev.accept("PHASE=CONNECT PASS user=" + ADMIN);
                int before = tableCount(a);
                ev.accept("SCHEMA_BEFORE tables=" + before);
                if (before != 14) {
                    if (before != 0) { ev.accept("STOP schema is neither empty nor complete"); return Result.TARGET; }
                    if (!"APPLY".equals(t.line("Type APPLY to create V001-V005 tables in the staff test schema: "))) return Result.NOT_CONFIRMED;
                    for (String f : MIGRATIONS) applyScript(a, StaffRealDbRunner.class.getResourceAsStream("/db/migration/" + f).readAllBytes());
                    ev.accept("SCHEMA_AFTER tables=" + tableCount(a));
                }
                if (tableCount(a) != 14) return Result.TARGET;
                if (!"GRANT".equals(t.line("Type GRANT to give the app account the least-privilege list: "))) return Result.NOT_CONFIRMED;
                applyScript(a, Files.readAllBytes(APP_GRANTS));
                ev.accept("PHASE=GRANT PASS");
                app = t.password("STAFF-IT app password: ");
                if (app == null || app.length == 0 || Arrays.equals(admin, app)) return Result.PASSWORD_REQUIRED;
                final String adminPw = new String(admin), appPw = new String(app);
                var scenarios = new StaffRealDbScenarios(new StaffRealDbScenarios.Db() {
                    public Connection admin() throws SQLException { return DriverManager.getConnection(url, ADMIN, adminPw); }
                    public Connection app() throws SQLException { return DriverManager.getConnection(url, APP, appPw); }
                }, ev);
                try { scenarios.insertFixtures(); }
                catch (AssertionError e) { ev.accept("STOP " + e.getMessage()); return Result.FIXTURE_TARGET_NOT_EMPTY; }
                scenarios.runAll();
            }
            ev.accept("PHASE=RELEASE PASS");
            return Result.PASS;
        } catch (Exception | AssertionError e) {
            ev.accept("STOP " + e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage()).replaceAll("(?i)password[^ ]*", "***"));
            return Result.STOPPED;
        } finally {
            if (admin != null) Arrays.fill(admin, '\0');
            if (app != null) Arrays.fill(app, '\0');
        }
    }

    static int tableCount(Connection c) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet r = s.executeQuery("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_type='BASE TABLE'")) {
            r.next(); return r.getInt(1); }
    }
    static void applyScript(Connection c, byte[] bytes) throws SQLException {
        String sql = new String(bytes, java.nio.charset.StandardCharsets.UTF_8).replaceAll("(?m)^--.*$", "");
        try (Statement s = c.createStatement()) {
            for (String stmt : sql.split(";\\s*\\n")) if (!stmt.isBlank()) s.execute(stmt);
        }
    }
}
