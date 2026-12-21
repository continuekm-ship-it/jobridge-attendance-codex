package jp.jobridge.attendance.config;

import java.io.Console;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import java.util.function.Consumer;

/**
 * QR-IMPL23 manual entry that prepares the dedicated local-integration schema (127.0.0.1:3307 only) AFTER the root setup draft was applied by the person.
 * Source-level gate: closed in this delivery; the PC launcher compiles a temporary copy with the gate opened (after separate approval).
 * --local-it-provision : as the setup account, applies V001-V006 to the EMPTY schema (typed APPLY), checks 15 tables / 144 columns, then the least-privilege
 *                        grants for the app account (typed GRANT).
 * --local-it-seed      : inserts the single settings row NOTIFICATION_SOUND once, only when the first administrator exists and the table is empty (typed SEED).
 * Operator input: one hidden password (setup account) and short typed words. Evidence lines contain no secret.
 */
public final class LocalItProvisionRunner {
    static final String URL = LocalIntegrationTarget.HOME_PROFILE.url();
    static final String SCHOOL_URL = LocalIntegrationTarget.SCHOOL_PROFILE.url();
    static final String SCHOOL_FLAG = "--environment=school";
    /** QR-IMPL30: the dedicated instance on the school PC (127.0.0.1:3307, own data directory). The URL equals the home URL; version and data directory are verified after connecting. */
    static final String ISOLATED_FLAG = "--environment=school-isolated";
    static final String ADMIN = "jobridge_local_it_admin";
    static final List<String> MIGRATIONS = List.of("V001__create_master_tables.sql", "V002__create_schedule_tables.sql", "V003__create_attendance_tables.sql",
            "V004__create_qr_tables.sql", "V005__create_operation_tables.sql", "V006__create_qr_terminal_guard.sql");
    static final Path GRANTS = Path.of("docs/real-db/local_it_app_grant_draft.sql");
    static final Path SEED = Path.of("docs/real-db/local_it_seed_draft.sql");

    private LocalItProvisionRunner() { }

    enum Result { PASS, GATE_CLOSED, CONSOLE_REQUIRED, ARGUMENTS, TARGET, PASSWORD_REQUIRED, NOT_CONFIRMED, NOT_READY, STOPPED }
    interface Terminal { String line(String prompt); char[] password(String prompt); }

    // This source-level gate has no command-line, property, environment, or approval-phrase override.
    private static boolean executionApproved() { return false; }

    public static void main(String[] args) {
        Console console = System.console();
        Terminal t = console == null ? null : new Terminal() {
            public String line(String p) { return console.readLine("%s", p); }
            public char[] password(String p) { return console.readPassword("%s", p); }
        };
        Result r = run(args, t, args != null && args.length == 2 && SCHOOL_FLAG.equals(args[1]) ? SCHOOL_URL : URL, executionApproved(), System.out::println);
        System.out.println("LOCALIT_PROVISION_RESULT=" + r);
        if (r != Result.PASS) System.exit(1);
    }

    static Result run(String[] args, Terminal t, String url, boolean approved, Consumer<String> ev) {
        if (args == null || args.length < 1 || args.length > 2 || !(args[0].equals("--local-it-provision") || args[0].equals("--local-it-seed"))) return Result.ARGUMENTS;
        if (args.length == 2 && !SCHOOL_FLAG.equals(args[1]) && !ISOLATED_FLAG.equals(args[1])) return Result.ARGUMENTS;
        boolean school = args.length == 2 && SCHOOL_FLAG.equals(args[1]), isolated = args.length == 2 && ISOLATED_FLAG.equals(args[1]), seed = args[0].equals("--local-it-seed");
        if (!approved) return Result.GATE_CLOSED;
        if (t == null) return Result.CONSOLE_REQUIRED;
        char[] admin = null;
        try {
            if (!url.equals(school ? SCHOOL_URL : URL)) return Result.TARGET;
            admin = t.password("LOCAL-IT setup account password: ");
            if (admin == null || admin.length == 0) return Result.PASSWORD_REQUIRED;
            try (Connection a = DriverManager.getConnection(url, ADMIN, new String(admin))) {
                a.setAutoCommit(true);
                ev.accept("PHASE=CONNECT PASS user=" + ADMIN);
                if (isolated && !isolatedServer(a)) { ev.accept("STOP server is not the dedicated school instance"); return Result.TARGET; }
                return seed ? seed(a, t, ev) : provision(a, t, ev);
            }
        } catch (Exception | AssertionError e) {
            ev.accept("STOP " + e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage()).replaceAll("(?i)password[^ ]*", "***"));
            return Result.STOPPED;
        } finally { if (admin != null) Arrays.fill(admin, '\0'); }
    }

    private static Result provision(Connection a, Terminal t, Consumer<String> ev) throws Exception {
        int before = StaffRealDbRunner.tableCount(a);
        ev.accept("SCHEMA_BEFORE tables=" + before);
        if (before != 15) {
            if (before != 0) { ev.accept("STOP schema is neither empty nor complete"); return Result.TARGET; }
            if (!"APPLY".equals(t.line("Type APPLY to create V001-V006 tables in the local integration schema: "))) return Result.NOT_CONFIRMED;
            for (String f : MIGRATIONS) StaffRealDbRunner.applyScript(a, LocalItProvisionRunner.class.getResourceAsStream("/db/migration/" + f).readAllBytes());
        }
        int tables = StaffRealDbRunner.tableCount(a), columns = columnCount(a);
        ev.accept("SCHEMA_AFTER tables=" + tables + " columns=" + columns);
        if (tables != LocalIntegrationTarget.TABLES || columns != LocalIntegrationTarget.COLUMNS) return Result.TARGET;
        if (!"GRANT".equals(t.line("Type GRANT to give the app account the least-privilege list: "))) return Result.NOT_CONFIRMED;
        StaffRealDbRunner.applyScript(a, Files.readAllBytes(GRANTS));
        ev.accept("PHASE=GRANT PASS");
        return Result.PASS;
    }

    private static Result seed(Connection a, Terminal t, Consumer<String> ev) throws Exception {
        long staff = count(a, "SELECT COUNT(*) FROM staff"), settings = count(a, "SELECT COUNT(*) FROM settings");
        ev.accept("SEED_BEFORE staff=" + staff + " settings=" + settings);
        if (staff != 1 || settings != 0) return Result.NOT_READY;
        if (!"SEED".equals(t.line("Type SEED to insert the single NOTIFICATION_SOUND settings row: "))) return Result.NOT_CONFIRMED;
        StaffRealDbRunner.applyScript(a, Files.readAllBytes(SEED));
        ev.accept("SEED_AFTER settings=" + count(a, "SELECT COUNT(*) FROM settings"));
        return Result.PASS;
    }

    /** Exact version and data directory of the dedicated instance (never the shared school server, never the home server). */
    private static boolean isolatedServer(Connection c) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet r = s.executeQuery("SELECT VERSION(), @@port, @@datadir")) {
            return r.next() && DatabaseEnvironment.SCHOOL_VERSION.equals(r.getString(1)) && "3307".equals(r.getString(2))
                    && LocalIntegrationTarget.SCHOOL_ISOLATED_DATA_DIRECTORY.equals(r.getString(3)) && !r.next();
        }
    }

    private static long count(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql)) { r.next(); return r.getLong(1); }
    }
    static int columnCount(Connection c) throws SQLException {
        return (int) count(c, "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE()");
    }
}
