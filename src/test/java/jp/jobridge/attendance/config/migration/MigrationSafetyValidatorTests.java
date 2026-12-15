package jp.jobridge.attendance.config.migration;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import jp.jobridge.attendance.config.migration.MigrationSafetyValidator.Target;
import jp.jobridge.attendance.config.migration.MigrationSafetyValidator.Mode;

class MigrationSafetyValidatorTests {
    static Map<String, byte[]> resources() throws IOException {
        Map<String, byte[]> result = new HashMap<>();
        for (String name : MigrationSafetyValidator.expectedNames()) {
            try (var stream = MigrationSafetyValidatorTests.class.getResourceAsStream("/db/migration/" + name)) {
                assertNotNull(stream);
                result.put(name, stream.readAllBytes());
            }
        }
        return result;
    }

    @Test void acceptsBothModes() {
        assertEquals(Mode.MIGRATE, MigrationSafetyValidator.mode("migrate"));
        assertEquals(Mode.VALIDATE, MigrationSafetyValidator.mode("validate"));
    }
    @ParameterizedTest @ValueSource(strings={"clean","repair","baseline","undo","info","MIGRATE"," migrate",""})
    void rejectsOtherModes(String mode) {
        assertEquals("MIGRATION_MODE_NOT_ALLOWED", assertThrows(IllegalStateException.class,
                () -> MigrationSafetyValidator.mode(mode)).getMessage());
    }
    @Test void rejectsNullMode() { assertThrows(IllegalStateException.class, () -> MigrationSafetyValidator.mode(null)); }
    @Test void acceptsOnlyExactTargetInputs() {
        for (Target target : Target.values()) {
            assertEquals(target, MigrationSafetyValidator.target(target.name().toLowerCase(java.util.Locale.ROOT)));
            assertDoesNotThrow(() -> MigrationSafetyValidator.checkInput(target, target.url(), target.user, "fake-secret"));
        }
    }
    @Test void cdItIsHomeOnlyAndBoundToTheDedicatedMigrator() {
        var target = MigrationSafetyValidator.target("cd_it");
        assertEquals("jdbc:mariadb://127.0.0.1:3307/jobridge_attendance_cd_it", target.url());
        assertDoesNotThrow(() -> MigrationSafetyValidator.checkInput(target, target.url(), target.user,
                "fixture-only", jp.jobridge.attendance.config.DatabaseEnvironment.HOME));
        assertThrows(IllegalStateException.class, () -> MigrationSafetyValidator.checkInput(target,
                jp.jobridge.attendance.config.DatabaseEnvironment.SCHOOL.url("test"), target.user,
                "fixture-only", jp.jobridge.attendance.config.DatabaseEnvironment.SCHOOL));
        assertThrows(IllegalStateException.class, () -> MigrationSafetyValidator.checkInput(target,
                target.url(), "root", "fixture-only"));
    }
    @ParameterizedTest @ValueSource(strings={"prod","default","unit","DEV","dev,test","test ",""})
    void rejectsOtherTargets(String target) {
        assertThrows(IllegalStateException.class, () -> MigrationSafetyValidator.target(target));
    }
    @Test void rejectsNullTarget() { assertThrows(IllegalStateException.class, () -> MigrationSafetyValidator.target(null)); }
    @ParameterizedTest @ValueSource(strings={"root","jobridge_dev_app","jobridge_test_migrator","jobridge_dev_migrator "})
    void rejectsWrongUser(String user) {
        assertThrows(IllegalStateException.class, () -> MigrationSafetyValidator.checkInput(Target.DEV, Target.DEV.url(), user, "fake-secret"));
    }
    @Test void rejectsUnsafeUrlAndBlankPassword() {
        for (String url : new String[]{null, Target.TEST.url(), Target.DEV.url()+"?x=y", Target.DEV.url().replace("3307","3306")}) {
            var error = assertThrows(IllegalStateException.class, () -> MigrationSafetyValidator.checkInput(Target.DEV,url,Target.DEV.user,"fake-secret"));
            assertEquals("MIGRATION_INPUT_NOT_ALLOWED", error.getMessage());
            assertNull(error.getCause());
        }
        assertThrows(IllegalStateException.class, () -> MigrationSafetyValidator.checkInput(Target.DEV,Target.DEV.url(),Target.DEV.user," "));
    }
    @Test void acceptsApprovedFiveAndPreservesExactBytes() throws IOException {
        var input = resources();
        var verified = MigrationSafetyValidator.verify(input);
        assertEquals(5, verified.names().size());
        for (String name : verified.names()) assertArrayEquals(input.get(name), verified.text(name).getBytes(StandardCharsets.UTF_8));
    }
    @Test void rejectsMissingResource() throws IOException {
        var input = resources(); input.remove(input.keySet().iterator().next());
        assertThrows(IllegalStateException.class, () -> MigrationSafetyValidator.verify(input));
    }
    @Test void rejectsExtraResource() throws IOException {
        var input = resources(); input.put("V006__fake.sql", new byte[0]);
        assertThrows(IllegalStateException.class, () -> MigrationSafetyValidator.verify(input));
    }
    @Test void rejectsRenamedResource() throws IOException {
        var input = resources(); input.put("V999__fake.sql", input.remove(input.keySet().iterator().next()));
        assertThrows(IllegalStateException.class, () -> MigrationSafetyValidator.verify(input));
    }
    @Test void rejectsChangedBytesForEachResource() throws IOException {
        for (String name : MigrationSafetyValidator.expectedNames()) {
            var input = resources(); input.get(name)[0] ^= 1;
            assertEquals("MIGRATION_RESOURCE_HASH_MISMATCH", assertThrows(IllegalStateException.class,
                    () -> MigrationSafetyValidator.verify(input)).getMessage());
        }
    }
    @Test void rejectsNullBytes() throws IOException {
        var input = resources(); input.put(input.keySet().iterator().next(), null);
        assertThrows(IllegalStateException.class, () -> MigrationSafetyValidator.verify(input));
    }
    @Test void snapshotCannotBeChangedThroughInput() throws IOException {
        var input = resources(); var verified = MigrationSafetyValidator.verify(input);
        String name = input.keySet().iterator().next(); String original = verified.text(name);
        input.get(name)[0] ^= 1; input.clear();
        assertEquals(original, verified.text(name)); assertEquals(5, verified.names().size());
        assertThrows(UnsupportedOperationException.class, () -> verified.names().clear());
        assertThrows(IllegalStateException.class, () -> verified.text("V006__fake.sql"));
    }
}
