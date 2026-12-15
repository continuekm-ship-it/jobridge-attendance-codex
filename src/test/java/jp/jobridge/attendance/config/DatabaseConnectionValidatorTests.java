package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import jp.jobridge.attendance.config.DatabaseConnectionValidator.AllowedConnection;
import jp.jobridge.attendance.config.DatabaseConnectionValidator.Reason;
import jp.jobridge.attendance.config.DatabaseConnectionValidator.Rejected;

class DatabaseConnectionValidatorTests {
    @org.junit.jupiter.api.Test
    void cdItUsesOnlyTheFixedUrlAndRoleAndIsRejectedByGenericConnectionValidation() {
        String url = "jdbc:mariadb://127.0.0.1:3307/jobridge_attendance_cd_it";
        String app = "jobridge_cd_it_app";
        String verify = "jobridge_cd_it_verify";
        DatabaseConnectionValidator.validateCdConnection(url, app, "fixture", false);
        DatabaseConnectionValidator.validateCdConnection(url, verify, "fixture", true);
        for (String user : java.util.List.of("root", "jobridge_test_app", "jobridge_dev_app", "jobridge_cd_it_migrator", verify)) {
            org.junit.jupiter.api.Assertions.assertThrows(DatabaseConnectionValidator.Rejected.class,
                    () -> DatabaseConnectionValidator.validateCdConnection(url, user, "fixture", false));
        }
        org.junit.jupiter.api.Assertions.assertThrows(DatabaseConnectionValidator.Rejected.class,
                () -> DatabaseConnectionValidator.validateCdConnection(url, app, "fixture", true));
        for (String candidate : java.util.List.of(url + "?allowMultiQueries=true", url.replace(":3307", ":3306"),
                url.replace("127.0.0.1", "localhost"), url.replace("cd_it", "dev"), url.replace("cd_it", "test"))) {
            org.junit.jupiter.api.Assertions.assertThrows(DatabaseConnectionValidator.Rejected.class,
                    () -> DatabaseConnectionValidator.validateCdConnection(candidate, app, "fixture", false));
        }
        var allowed = new DatabaseConnectionValidator.AllowedConnection(url, app, "jobridge_cd_it_migrator");
        org.junit.jupiter.api.Assertions.assertThrows(DatabaseConnectionValidator.Rejected.class,
                () -> DatabaseConnectionValidator.validateConnection(allowed, url, app, "fixture"));
        String existingUrl = url.replace("cd_it", "test");
        var reservedActor = new DatabaseConnectionValidator.AllowedConnection(existingUrl, app, "jobridge_test_migrator");
        org.junit.jupiter.api.Assertions.assertThrows(DatabaseConnectionValidator.Rejected.class,
                () -> DatabaseConnectionValidator.validateConnection(reservedActor, existingUrl, app, "fixture"));
    }
    private static final String URL = "jdbc:mariadb://127.0.0.1:3307/fake_db";
    private static final String USER = "fake_app";
    private static final String PASSWORD = " fake-password ";
    private static final String MIGRATION_USER = "fake_migration";
    private static final AllowedConnection POLICY = new AllowedConnection(URL, USER, MIGRATION_USER);

    @Test
    void schoolIsAnExplicitTestMigrationPolicyOnly() {
        String school = DatabaseEnvironment.SCHOOL.url("test");
        var policy = new AllowedConnection(school, "jobridge_test_migrator", "jobridge_test_app");
        assertDoesNotThrow(() -> DatabaseConnectionValidator.validateConnection(policy, school,
                "jobridge_test_migrator", PASSWORD, DatabaseEnvironment.SCHOOL));
        assertThrows(DatabaseConnectionValidator.Rejected.class, () -> DatabaseConnectionValidator.validateConnection(
                policy, school, "jobridge_test_migrator", PASSWORD));
        assertThrows(DatabaseConnectionValidator.Rejected.class, () -> DatabaseConnectionValidator.validateConnection(
                policy, DatabaseEnvironment.HOME.url("test"), "jobridge_test_migrator", PASSWORD, DatabaseEnvironment.SCHOOL));
        String dev = DatabaseEnvironment.SCHOOL.url("dev");
        assertThrows(DatabaseConnectionValidator.Rejected.class, () -> DatabaseConnectionValidator.validateConnection(
                new AllowedConnection(dev, "jobridge_dev_migrator", "jobridge_dev_app"), dev,
                "jobridge_dev_migrator", PASSWORD, DatabaseEnvironment.SCHOOL));
        assertThrows(DatabaseConnectionValidator.Rejected.class, () -> DatabaseConnectionValidator.validateConnection(
                new AllowedConnection(school, "jobridge_test_app", "jobridge_test_migrator"), school,
                "jobridge_test_app", PASSWORD, DatabaseEnvironment.SCHOOL));
    }

    @Test
    void acceptsAnExactMatch() {
        assertDoesNotThrow(() -> DatabaseConnectionValidator.validateConnection(POLICY, URL, USER, PASSWORD));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "jdbc:mariadb://127.0.0.1:3306/fake_db",
        "jdbc:mariadb://127.0.0.1:3307/other_db",
        "jdbc:mariadb://db.example.invalid:3307/fake_db",
        "jdbc:mariadb://127.0.0.1:3308/fake_db",
        "jdbc:mariadb://localhost:3307/fake_db",
        "jdbc:mariadb://127.0.0.1:3307,127.0.0.2:3307/fake_db",
        "jdbc:mariadb://127.0.0.1:3307/fake_db?useSsl=false",
        "jdbc:mariadb://fake@127.0.0.1:3307/fake_db",
        "jdbc:mariadb://127.0.0.1:3307/fake_db "
    })
    void rejectsUrlVariants(String url) {
        assertRejected(Reason.URL_NOT_ALLOWED, POLICY, url, USER, PASSWORD);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "jdbc:mariadb://127.0.0.1:3306/fake_db",
        "jdbc:mariadb://127.0.0.1:65536/fake_db",
        "jdbc:mariadb://db.example.invalid:3307/fake_db",
        "jdbc:mariadb://127.0.0.1:3307/fake_db?useSsl=false"
    })
    void rejectsUnsafeUrlEvenWhenItMatchesTheFixedPolicy(String url) {
        assertRejected(Reason.URL_NOT_ALLOWED, new AllowedConnection(url, USER, MIGRATION_USER),
                url, USER, PASSWORD);
    }

    @ParameterizedTest
    @ValueSource(strings = {"root", "fake_migration", "fake_other", " fake_app"})
    void rejectsUnauthorizedUsernames(String username) {
        assertRejected(Reason.USERNAME_NOT_ALLOWED, POLICY, URL, username, PASSWORD);
    }

    @ParameterizedTest
    @ValueSource(strings = {"root", "fake_migration"})
    void rejectsReservedUsernamesEvenIfUsedAsTheAllowedUsername(String username) {
        assertRejected(Reason.USERNAME_NOT_ALLOWED, new AllowedConnection(URL, username, MIGRATION_USER),
                URL, username, PASSWORD);
    }

    @ParameterizedTest
    @MethodSource("missingSettings")
    void rejectsMissingOrBlankSettings(String url, String username, String password) {
        assertRejected(Reason.MISSING_CONNECTION_SETTING, POLICY, url, username, password);
    }

    static Stream<Arguments> missingSettings() {
        return Stream.of(
                Arguments.of(null, USER, PASSWORD), Arguments.of(" ", USER, PASSWORD),
                Arguments.of(URL, null, PASSWORD), Arguments.of(URL, " ", PASSWORD),
                Arguments.of(URL, USER, null), Arguments.of(URL, USER, " "));
    }

    @Test
    void rejectsMissingFixedPolicy() {
        assertRejected(Reason.POLICY_UNAPPROVED, null, URL, USER, PASSWORD);
        assertRejected(Reason.POLICY_UNAPPROVED, new AllowedConnection(URL, null, MIGRATION_USER),
                URL, USER, PASSWORD);
    }

    private static void assertRejected(Reason reason, AllowedConnection policy, String url,
            String username, String password) {
        var failure = assertThrows(Rejected.class,
                () -> DatabaseConnectionValidator.validateConnection(policy, url, username, password));
        assertEquals(reason.name(), failure.getMessage());
    }
    @Test
    void candidateDevAndTestValuesArePureValidationOnly() {
        for (String profile : new String[]{"dev", "test"}) {
            String url = "jdbc:mariadb://127.0.0.1:3307/jobridge_attendance_" + profile;
            String user = "jobridge_" + profile + "_app";
            String migrator = "jobridge_" + profile + "_migrator";
            var policy = new AllowedConnection(url, user, migrator);
            assertDoesNotThrow(() -> DatabaseConnectionValidator.validateConnection(policy, url, user, PASSWORD));
            assertRejected(Reason.USERNAME_NOT_ALLOWED, policy, url, migrator, PASSWORD);
        }
    }
}
