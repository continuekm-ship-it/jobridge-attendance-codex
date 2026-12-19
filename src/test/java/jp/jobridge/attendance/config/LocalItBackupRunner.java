package jp.jobridge.attendance.config;

import java.io.Console;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.function.Consumer;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * QR-IMPL25 operator-run manual backup (design item 6d, script method; there is no application screen for it).
 * --local-it-backup : as the setup account reads the 15 tables of the local integration schema in ONE consistent snapshot, builds the SQL dump in memory,
 *                     encrypts it (AES-256-GCM, key from a typed passphrase via PBKDF2-HMAC-SHA256) and writes ONLY the encrypted file plus a manifest
 *                     (table row counts, table checksums, SHA-256 of the encrypted file). No plain dump file is ever written.
 * --local-it-restore-check : decrypts the newest backup (hash checked first), restores it into the EMPTY isolated schema jobridge_attendance_local_it_restore,
 *                     compares row counts and table checksums with the manifest, then empties the restore schema again (typed DROP-RESTORE).
 * Source-level gate: closed in this delivery; the PC launcher compiles a temporary copy with the gate opened (after separate approval).
 * Operator input: hidden setup-account password, hidden backup passphrase (twice when creating), short typed words. No secret is printed or stored.
 */
public final class LocalItBackupRunner {
    static final String HOST = "jdbc:mariadb://127.0.0.1:3307/";
    static final String SOURCE = "jobridge_attendance_local_it", RESTORE = "jobridge_attendance_local_it_restore", ADMIN = "jobridge_local_it_admin";
    static final byte[] MAGIC = "JBBK1".getBytes(StandardCharsets.US_ASCII);
    static final int PBKDF2_ITERATIONS = 210_000;

    private LocalItBackupRunner() { }

    enum Result { PASS, GATE_CLOSED, CONSOLE_REQUIRED, ARGUMENTS, TARGET, PASSWORD_REQUIRED, NOT_CONFIRMED, NOT_READY, MISMATCH, STOPPED }

    // This source-level gate has no command-line, property, environment, or approval-phrase override.
    private static boolean executionApproved() { return false; }

    public static void main(String[] args) {
        Console console = System.console();
        LocalItProvisionRunner.Terminal t = console == null ? null : new LocalItProvisionRunner.Terminal() {
            public String line(String p) { return console.readLine("%s", p); }
            public char[] password(String p) { return console.readPassword("%s", p); }
        };
        Result r = run(args, t, HOST, Path.of(System.getProperty("user.dir")).toAbsolutePath().getParent().resolve("backup-local-it"), executionApproved(), System.out::println);
        System.out.println("LOCALIT_BACKUP_RESULT=" + r);
        if (r != Result.PASS) System.exit(1);
    }

    static Result run(String[] args, LocalItProvisionRunner.Terminal t, String host, Path dir, boolean approved, Consumer<String> ev) {
        if (args == null || args.length != 1 || !(args[0].equals("--local-it-backup") || args[0].equals("--local-it-restore-check"))) return Result.ARGUMENTS;
        boolean backup = args[0].equals("--local-it-backup");
        if (!approved) return Result.GATE_CLOSED;
        if (t == null) return Result.CONSOLE_REQUIRED;
        if (!host.equals(HOST) && !host.matches("jdbc:mariadb://127\\.0\\.0\\.1:3307/")) return Result.TARGET;
        char[] admin = null, pass = null, pass2 = null;
        try {
            admin = t.password("LOCAL-IT setup account password: ");
            if (admin == null || admin.length == 0) return Result.PASSWORD_REQUIRED;
            pass = t.password("Backup passphrase (12+ characters, remember it; it is not stored anywhere): ");
            if (pass == null || pass.length < 12) return Result.PASSWORD_REQUIRED;
            if (backup) {
                pass2 = t.password("Backup passphrase again: ");
                if (pass2 == null || !Arrays.equals(pass, pass2)) return Result.PASSWORD_REQUIRED;
            }
            String adminPw = new String(admin);
            return backup ? backup(host, adminPw, pass, dir, t, ev) : restoreCheck(host, adminPw, pass, dir, t, ev);
        } catch (Exception | AssertionError e) {
            ev.accept("STOP " + e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage()).replaceAll("(?i)password[^ ]*", "***"));
            return Result.STOPPED;
        } finally { for (char[] a : new char[][] {admin, pass, pass2}) if (a != null) Arrays.fill(a, '\0'); }
    }

    // ---------- backup ----------
    private static Result backup(String host, String adminPw, char[] pass, Path dir, LocalItProvisionRunner.Terminal t, Consumer<String> ev) throws Exception {
        try (Connection c = DriverManager.getConnection(host + SOURCE, ADMIN, adminPw)) {
            List<String> tables = tables(c);
            if (tables.size() != LocalIntegrationTarget.TABLES) { ev.accept("STOP source has " + tables.size() + " tables"); return Result.TARGET; }
            if (!"BACKUP".equals(t.line("Type BACKUP to write one encrypted backup of " + SOURCE + ": "))) return Result.NOT_CONFIRMED;
            Files.createDirectories(dir);
            c.setAutoCommit(false);
            c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            StringBuilder sql = new StringBuilder("SET FOREIGN_KEY_CHECKS=0\nSET NAMES utf8mb4\n");
            var manifest = new StringBuilder();
            try (Statement s = c.createStatement()) {
                s.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT");
                for (String table : tables) {
                    String create;
                    try (ResultSet r = s.executeQuery("SHOW CREATE TABLE `" + table + "`")) { r.next(); create = r.getString(2).replace("\r", " ").replace("\n", " "); }
                    sql.append("DROP TABLE IF EXISTS `").append(table).append("`\n").append(create).append('\n');
                    var part = new StringBuilder();
                    long rows = dumpRows(s, table, part);
                    sql.append(part);
                    manifest.append("TABLE ").append(table).append(" rows=").append(rows).append(" checksum=").append(sha256(part.toString().getBytes(StandardCharsets.UTF_8))).append('\n');
                    ev.accept("DUMPED " + table + " rows=" + rows);
                }
                c.rollback();
            }
            sql.append("SET FOREIGN_KEY_CHECKS=1\n");
            byte[] plain = sql.toString().getBytes(StandardCharsets.UTF_8);
            byte[] enc = encrypt(plain, pass);
            String stamp = LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
            Path file = dir.resolve("local_it_" + stamp + ".jbbk");
            Files.write(file, enc, StandardOpenOption.CREATE_NEW);
            String hash = sha256(enc);
            Files.writeString(dir.resolve("local_it_" + stamp + ".manifest.txt"), "FILE " + file.getFileName() + "\nSHA256 " + hash + "\nBYTES " + enc.length + "\nCREATED "
                    + Instant.now() + "\nSCHEMA " + SOURCE + "\n" + manifest, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
            ev.accept("BACKUP_FILE " + file.getFileName() + " bytes=" + enc.length + " sha256=" + hash);
            ev.accept("BACKUP_DIR " + dir);
            return Result.PASS;
        }
    }

    static List<String> tables(Connection c) throws SQLException {
        var out = new ArrayList<String>();
        try (Statement s = c.createStatement(); ResultSet r = s.executeQuery("SELECT table_name FROM information_schema.tables WHERE table_schema=DATABASE() AND table_type='BASE TABLE' ORDER BY table_name")) {
            while (r.next()) out.add(r.getString(1));
        }
        return out;
    }

    private static long dumpRows(Statement s, String table, StringBuilder sql) throws SQLException {
        long n = 0;
        var names = new ArrayList<String>();   // generated (virtual/stored) columns are computed by the server and must not be inserted
        try (ResultSet r = s.executeQuery("SELECT column_name FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='" + table
                + "' AND (generation_expression IS NULL OR generation_expression='') ORDER BY ordinal_position")) { while (r.next()) names.add(r.getString(1)); }
        var cols = new StringBuilder();
        for (int i = 0; i < names.size(); i++) cols.append(i > 0 ? "," : "").append('`').append(names.get(i)).append('`');
        try (ResultSet r = s.executeQuery("SELECT " + cols + " FROM `" + table + "` ORDER BY " + cols)) {
            ResultSetMetaData m = r.getMetaData();
            while (r.next()) {
                sql.append("INSERT INTO `").append(table).append("` (").append(cols).append(") VALUES (");
                for (int i = 1; i <= m.getColumnCount(); i++) {
                    if (i > 1) sql.append(',');
                    int type = m.getColumnType(i);
                    boolean binary = type == Types.BINARY || type == Types.VARBINARY || type == Types.LONGVARBINARY || type == Types.BLOB;
                    String text = binary ? null : r.getString(i);
                    byte[] raw = binary ? r.getBytes(i) : null;
                    if (binary ? raw == null : text == null) { sql.append("NULL"); continue; }
                    boolean numeric = switch (type) { case Types.TINYINT, Types.SMALLINT, Types.INTEGER, Types.BIGINT, Types.DECIMAL, Types.NUMERIC, Types.FLOAT, Types.DOUBLE, Types.REAL -> true; default -> false; };
                    if (type == Types.BIT || type == Types.BOOLEAN) { sql.append(r.getBoolean(i) ? "1" : "0"); continue; }
                    if (numeric) { sql.append(text); continue; }
                    sql.append(binary ? "X'" + hex(raw) + "'" : "CONVERT(X'" + hex(text.getBytes(StandardCharsets.UTF_8)) + "' USING utf8mb4)");
                }
                sql.append(")\n");
                n++;
            }
        }
        return n;
    }

    /** Content checksum independent of storage details: SHA-256 over the canonical, ordered INSERT lines of the table. */
    static String checksum(Statement s, String table) throws Exception {
        var part = new StringBuilder();
        dumpRows(s, table, part);
        return sha256(part.toString().getBytes(StandardCharsets.UTF_8));
    }

    // ---------- restore check ----------
    private static Result restoreCheck(String host, String adminPw, char[] pass, Path dir, LocalItProvisionRunner.Terminal t, Consumer<String> ev) throws Exception {
        Path manifestPath;
        try (var l = Files.list(dir)) { manifestPath = l.filter(p -> p.getFileName().toString().endsWith(".manifest.txt")).max(Comparator.naturalOrder()).orElse(null); }
        if (manifestPath == null) { ev.accept("STOP no backup manifest in " + dir); return Result.NOT_READY; }
        List<String> mf = Files.readAllLines(manifestPath, StandardCharsets.UTF_8);
        Path file = dir.resolve(mf.stream().filter(x -> x.startsWith("FILE ")).findFirst().orElseThrow().substring(5));
        String expectHash = mf.stream().filter(x -> x.startsWith("SHA256 ")).findFirst().orElseThrow().substring(7);
        byte[] enc = Files.readAllBytes(file);
        if (!sha256(enc).equals(expectHash)) { ev.accept("STOP backup file hash differs from the manifest"); return Result.MISMATCH; }
        ev.accept("HASH_OK " + file.getFileName());
        byte[] plain = decrypt(enc, pass);          // wrong passphrase / tampering -> AEADBadTagException -> STOPPED
        ev.accept("DECRYPT_OK bytes=" + plain.length);
        try (Connection c = DriverManager.getConnection(host + RESTORE, ADMIN, adminPw)) {
            if (tables(c).size() != 0) { ev.accept("STOP the restore schema is not empty"); return Result.NOT_READY; }
            if (!"RESTORE".equals(t.line("Type RESTORE to load the backup into the isolated restore schema " + RESTORE + ": "))) return Result.NOT_CONFIRMED;
            try (Statement s = c.createStatement()) {
                for (String stmt : new String(plain, StandardCharsets.UTF_8).split("\n")) if (!stmt.isBlank()) s.execute(stmt);
                int checked = 0;
                for (String line : mf) {
                    if (!line.startsWith("TABLE ")) continue;
                    String[] p = line.split(" ");
                    String table = p[1], rows = p[2].substring(5), sum = p[3].substring(9);
                    long actual; try (ResultSet r = s.executeQuery("SELECT COUNT(*) FROM `" + table + "`")) { r.next(); actual = r.getLong(1); }
                    String actualSum = checksum(s, table);
                    boolean ok = String.valueOf(actual).equals(rows) && actualSum.equals(sum);
                    ev.accept("RESTORED " + table + " rows=" + actual + (ok ? " MATCH" : " MISMATCH expected rows=" + rows + " checksum=" + sum + " actual=" + actualSum));
                    if (!ok) return Result.MISMATCH;
                    checked++;
                }
                ev.accept("RESTORE_VERIFIED tables=" + checked);
                if (!"DROP-RESTORE".equals(t.line("Type DROP-RESTORE to empty the restore schema again: "))) { ev.accept("RESTORE_SCHEMA_LEFT_FILLED (empty it before the next check)"); return Result.NOT_CONFIRMED; }
                s.execute("SET FOREIGN_KEY_CHECKS=0");
                for (String table : tables(c)) s.execute("DROP TABLE `" + table + "`");
                ev.accept("RESTORE_SCHEMA_EMPTIED");
            }
            return Result.PASS;
        }
    }

    // ---------- crypto / helpers ----------
    static byte[] encrypt(byte[] plain, char[] pass) throws Exception {
        var rnd = new SecureRandom(); byte[] salt = new byte[16], iv = new byte[12]; rnd.nextBytes(salt); rnd.nextBytes(iv);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, key(pass, salt), new GCMParameterSpec(128, iv)); c.updateAAD(MAGIC);
        byte[] body = c.doFinal(plain);
        byte[] out = new byte[MAGIC.length + 16 + 12 + body.length];
        System.arraycopy(MAGIC, 0, out, 0, MAGIC.length); System.arraycopy(salt, 0, out, MAGIC.length, 16); System.arraycopy(iv, 0, out, MAGIC.length + 16, 12);
        System.arraycopy(body, 0, out, MAGIC.length + 28, body.length);
        return out;
    }
    static byte[] decrypt(byte[] enc, char[] pass) throws Exception {
        for (int i = 0; i < MAGIC.length; i++) if (enc.length < MAGIC.length + 28 || enc[i] != MAGIC[i]) throw new IllegalStateException("not a JBBK1 backup");
        byte[] salt = Arrays.copyOfRange(enc, MAGIC.length, MAGIC.length + 16), iv = Arrays.copyOfRange(enc, MAGIC.length + 16, MAGIC.length + 28);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, key(pass, salt), new GCMParameterSpec(128, iv)); c.updateAAD(MAGIC);
        return c.doFinal(enc, MAGIC.length + 28, enc.length - MAGIC.length - 28);
    }
    private static SecretKeySpec key(char[] pass, byte[] salt) throws Exception {
        return new SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(new PBEKeySpec(pass, salt, PBKDF2_ITERATIONS, 256)).getEncoded(), "AES");
    }
    static String sha256(byte[] b) throws Exception { return hex(MessageDigest.getInstance("SHA-256").digest(b)); }
    static String hex(byte[] b) { var sb = new StringBuilder(b.length * 2); for (byte x : b) sb.append(String.format("%02x", x)); return sb.toString(); }
}
