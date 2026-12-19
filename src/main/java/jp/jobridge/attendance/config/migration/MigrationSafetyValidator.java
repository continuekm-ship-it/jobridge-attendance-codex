package jp.jobridge.attendance.config.migration;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.Set;
import jp.jobridge.attendance.config.DatabaseEnvironment;

final class MigrationSafetyValidator {
    static final String LOCATION = "classpath:db/migration";
    private static final Map<String, String> HASHES = Map.of(
            "V001__create_master_tables.sql", "88273d90bcbc6333423422fe030050b2fe67b16cc609d9bd022f296137327981",
            "V002__create_schedule_tables.sql", "96f81c53b8595c5b2109758ec45a0107d2a7d6726bed13d00bf518f0d06b5374",
            "V003__create_attendance_tables.sql", "0bd75b14171711a779dfc9b84cb96e406ba3855292882c0b5f00c9293a041f10",
            "V004__create_qr_tables.sql", "79be0a56e546561992a8e5234e1f403c23d095fae4fd25b246f5bdac1bd3c01c",
            "V005__create_operation_tables.sql", "89de2fb093180282371cac91c14ed68bc5d799150d447f0ac977439e92d3dc6b",
            "V006__create_qr_terminal_guard.sql", "255b25d117202b7f6f4a7e6325778259b7c400bb996c957de240779e2aa4395a");

    private MigrationSafetyValidator() { }

    enum Mode { MIGRATE, VALIDATE }
    enum Target {
        DEV("jobridge_attendance_dev", "jobridge_dev_migrator"),
        TEST("jobridge_attendance_test", "jobridge_test_migrator"),
        CD_IT("jobridge_attendance_cd_it", "jobridge_cd_it_migrator");
        final String schema;
        final String user;
        Target(String schema, String user) { this.schema = schema; this.user = user; }
        String url() { return "jdbc:mariadb://127.0.0.1:3307/" + schema; }
    }

    static Mode mode(String input) {
        if ("migrate".equals(input)) return Mode.MIGRATE;
        if ("validate".equals(input)) return Mode.VALIDATE;
        throw rejected("MIGRATION_MODE_NOT_ALLOWED");
    }

    static Target target(String input) {
        if ("dev".equals(input)) return Target.DEV;
        if ("test".equals(input)) return Target.TEST;
        if ("cd_it".equals(input)) return Target.CD_IT;
        throw rejected("MIGRATION_TARGET_NOT_ALLOWED");
    }

    // Candidate input checks are not permission to connect.
    static void checkInput(Target target, String url, String user, String password) {
        checkInput(target, url, user, password, DatabaseEnvironment.HOME);
    }

    static void checkInput(Target target, String url, String user, String password, DatabaseEnvironment environment) {
        if (target == null || environment == null || (environment == DatabaseEnvironment.SCHOOL && target != Target.TEST)
                || (target == Target.CD_IT && environment != DatabaseEnvironment.HOME)
                || !(environment == DatabaseEnvironment.HOME ? target.url() : environment.url("test")).equals(url)
                || !target.user.equals(user) || password == null || password.isBlank()) {
            throw rejected("MIGRATION_INPUT_NOT_ALLOWED");
        }
    }

    static Set<String> expectedNames() { return HASHES.keySet(); }

    // Only immutable decoded content leaves this boundary. No filesystem or JDBC access.
    static VerifiedSql verify(Map<String, byte[]> candidates) {
        if (candidates == null || !HASHES.keySet().equals(candidates.keySet())) {
            throw rejected("MIGRATION_RESOURCE_SET_MISMATCH");
        }
        Map<String, String> snapshot = new TreeMap<>();
        for (var entry : HASHES.entrySet()) {
            byte[] supplied = candidates.get(entry.getKey());
            if (supplied == null) throw rejected("MIGRATION_RESOURCE_MISSING");
            byte[] bytes = supplied.clone();
            if (!entry.getValue().equals(sha256(bytes))) {
                throw rejected("MIGRATION_RESOURCE_HASH_MISMATCH");
            }
            for (byte value : bytes) {
                if (value == '\r') {
                    throw rejected("MIGRATION_RESOURCE_ENCODING_INVALID");
                }
            }
            try {
                String sql = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(bytes)).toString();
                snapshot.put(entry.getKey(), sql);
            } catch (CharacterCodingException ex) {
                throw rejected("MIGRATION_RESOURCE_ENCODING_INVALID");
            }
        }
        return new VerifiedSql(snapshot);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw rejected("MIGRATION_HASH_UNAVAILABLE");
        }
    }

    static final class VerifiedSql {
        private final Map<String, String> content;
        private VerifiedSql(Map<String, String> content) { this.content = Map.copyOf(content); }
        Set<String> names() { return content.keySet(); }
        String text(String name) {
            String sql = name == null ? null : content.get(name);
            if (sql == null) throw rejected("MIGRATION_RESOURCE_NOT_ALLOWED");
            return sql;
        }
    }

    static IllegalStateException rejected(String reason) { return new IllegalStateException(reason); }
}
