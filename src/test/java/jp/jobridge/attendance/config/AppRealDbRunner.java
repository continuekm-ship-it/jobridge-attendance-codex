package jp.jobridge.attendance.config;

import java.io.Console;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import java.util.function.Consumer;

/**
 * QR-IMPL15 manual entry for the dedicated combined real-DB test schema of slices 2-6 (users, schedules, attendance, read model, operations),
 * 127.0.0.1:3307 only. Source-level gate: closed in this delivery; opened only by a separately approved 12/22 file replacement.
 * Operator input: 2 hidden passwords (admin, app) and 2 short typed words (APPLY for DDL, GRANT for privileges).
 * Between the five scenario groups the runner empties the 14 tables of THIS schema only (TRUNCATE as the schema-owner account), and only after
 * checking that the schema held no rows before the first group. Evidence lines contain no secret, token or SQL parameter.
 */
public final class AppRealDbRunner {
    static final String URL = "jdbc:mariadb://127.0.0.1:3307/jobridge_attendance_app_it";
    static final String ADMIN = "jobridge_app_it_admin", APP = "jobridge_app_it_app";
    static final List<String> MIGRATIONS = StaffRealDbRunner.MIGRATIONS;
    static final Path APP_GRANTS = Path.of("docs/real-db/app_it_app_grant_draft.sql");

    private AppRealDbRunner() { }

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
        System.out.println("APPIT_RESULT=" + r);
        if (r != Result.PASS) System.exit(1);
    }

    @FunctionalInterface private interface Group { void run(String url, String adminPw, String appPw, Consumer<String> ev) throws Exception; }
    private static final LinkedHashMap<String, Group> GROUPS = new LinkedHashMap<>();
    static {
        GROUPS.put("USERS", (url, a, p, ev) -> { var s = new UserRealDbScenarios(new UserRealDbScenarios.Db() {
            public Connection admin() throws SQLException { return DriverManager.getConnection(url, ADMIN, a); }
            public Connection app() throws SQLException { return DriverManager.getConnection(url, APP, p); } }, ev); s.insertFixtures(); s.runAll(); });
        GROUPS.put("SCHEDULES", (url, a, p, ev) -> { var s = new ScheduleRealDbScenarios(new ScheduleRealDbScenarios.Db() {
            public Connection admin() throws SQLException { return DriverManager.getConnection(url, ADMIN, a); }
            public Connection app() throws SQLException { return DriverManager.getConnection(url, APP, p); } }, ev); s.insertFixtures(); s.runAll(); });
        GROUPS.put("ATTENDANCE", (url, a, p, ev) -> { var s = new AttendanceRealDbScenarios(new AttendanceRealDbScenarios.Db() {
            public Connection admin() throws SQLException { return DriverManager.getConnection(url, ADMIN, a); }
            public Connection app() throws SQLException { return DriverManager.getConnection(url, APP, p); } }, ev); s.insertFixtures(); s.runAll(); });
        GROUPS.put("READMODEL", (url, a, p, ev) -> { var s = new ReadModelRealDbScenarios(new ReadModelRealDbScenarios.Db() {
            public Connection admin() throws SQLException { return DriverManager.getConnection(url, ADMIN, a); }
            public Connection app() throws SQLException { return DriverManager.getConnection(url, APP, p); } }, ev); s.insertFixtures(); s.runAll(); });
        GROUPS.put("OPERATIONS", (url, a, p, ev) -> { var s = new OperationsRealDbScenarios(new OperationsRealDbScenarios.Db() {
            public Connection admin() throws SQLException { return DriverManager.getConnection(url, ADMIN, a); }
            public Connection app() throws SQLException { return DriverManager.getConnection(url, APP, p); } }, ev); s.insertFixtures(); s.runAll(); });
    }

    static Result run(String[] args, Terminal t, String url, boolean approved, Consumer<String> ev) {
        if (!Arrays.equals(args, new String[] {"--app-it"})) return Result.ARGUMENTS;
        if (!approved) return Result.GATE_CLOSED;
        if (t == null) return Result.CONSOLE_REQUIRED;
        char[] admin = null, app = null;
        try {
            if (!url.startsWith("jdbc:mariadb://127.0.0.1:") || !url.endsWith("/jobridge_attendance_app_it")) return Result.TARGET;
            admin = t.password("APP-IT admin password: ");
            if (admin == null || admin.length == 0) return Result.PASSWORD_REQUIRED;
            final String adminPw = new String(admin);
            try (Connection a = DriverManager.getConnection(url, ADMIN, adminPw)) {
                a.setAutoCommit(true);
                ev.accept("PHASE=CONNECT PASS user=" + ADMIN);
                int before = StaffRealDbRunner.tableCount(a);
                ev.accept("SCHEMA_BEFORE tables=" + before);
                if (before != 14) {
                    if (before != 0) { ev.accept("STOP schema is neither empty nor complete"); return Result.TARGET; }
                    if (!"APPLY".equals(t.line("Type APPLY to create V001-V005 tables in the app test schema: "))) return Result.NOT_CONFIRMED;
                    for (String f : MIGRATIONS) StaffRealDbRunner.applyScript(a, AppRealDbRunner.class.getResourceAsStream("/db/migration/" + f).readAllBytes());
                    ev.accept("SCHEMA_AFTER tables=" + StaffRealDbRunner.tableCount(a));
                }
                if (StaffRealDbRunner.tableCount(a) != 14) return Result.TARGET;
                if (rowCount(a) != 0) { ev.accept("STOP schema already holds rows"); return Result.FIXTURE_TARGET_NOT_EMPTY; }
                if (!"GRANT".equals(t.line("Type GRANT to give the app account the least-privilege list: "))) return Result.NOT_CONFIRMED;
                StaffRealDbRunner.applyScript(a, Files.readAllBytes(APP_GRANTS));
                ev.accept("PHASE=GRANT PASS");
                app = t.password("APP-IT app password: ");
                if (app == null || app.length == 0 || Arrays.equals(admin, app)) return Result.PASSWORD_REQUIRED;
                final String appPw = new String(app);
                boolean first = true;
                for (var g : GROUPS.entrySet()) {
                    if (!first) { wipe(a); ev.accept("WIPE tables=14 rows=" + rowCount(a)); }
                    first = false;
                    ev.accept("GROUP=" + g.getKey() + " START");
                    try { g.getValue().run(url, adminPw, appPw, ev); }
                    catch (AssertionError e) { ev.accept("STOP GROUP=" + g.getKey() + " " + e.getMessage()); return Result.STOPPED; }
                    ev.accept("GROUP=" + g.getKey() + " PASS");
                }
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

    private static List<String> tables(Connection c) throws SQLException {
        var names = new ArrayList<String>();
        try (Statement s = c.createStatement(); ResultSet r = s.executeQuery("SELECT table_name FROM information_schema.tables WHERE table_schema=DATABASE() AND table_type='BASE TABLE' ORDER BY table_name")) {
            while (r.next()) names.add(r.getString(1));
        }
        return names;
    }
    static long rowCount(Connection c) throws SQLException {
        long total = 0;
        for (String n : tables(c)) { try (Statement s = c.createStatement(); ResultSet r = s.executeQuery("SELECT COUNT(*) FROM `" + n + "`")) { r.next(); total += r.getLong(1); } }
        return total;
    }
    /** Empties only the tables of the connected (disposable) schema and resets ids; the caller has verified the schema name. */
    static void wipe(Connection c) throws SQLException {
        try (Statement s = c.createStatement()) {
            s.execute("SET FOREIGN_KEY_CHECKS=0");
            try { for (String n : tables(c)) s.execute("TRUNCATE TABLE `" + n + "`"); }
            finally { s.execute("SET FOREIGN_KEY_CHECKS=1"); }
        }
    }
}
