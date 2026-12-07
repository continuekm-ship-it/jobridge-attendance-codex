package jp.jobridge.attendance.config.migration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.nio.charset.StandardCharsets;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import jp.jobridge.attendance.config.migration.MigrationSafetyValidator.Target;

class FoundationMigrationToolTests {
    @Test void entryPointAlwaysRefusesBeforeReadingCredentials() {
        var error = assertThrows(IllegalStateException.class, () -> FoundationMigrationTool.main(new String[]{"migrate","dev","fake-secret"}));
        assertEquals("MIGRATION_NOT_APPROVED", error.getMessage()); assertNull(error.getCause());
    }
    @ParameterizedTest @ValueSource(strings={"migrate","validate"})
    void validModesCannotInvokeBackend(String mode) {
        for (String target : new String[]{"dev","test"}) {
            Runnable backend = mock(Runnable.class);
            assertEquals("MIGRATION_NOT_APPROVED", assertThrows(IllegalStateException.class,
                    () -> FoundationMigrationTool.execute(mode,target,backend)).getMessage());
            verifyNoInteractions(backend);
        }
    }
    @Test void invalidModeOrTargetCannotInvokeBackend() {
        Runnable backend = mock(Runnable.class);
        assertThrows(IllegalStateException.class, () -> FoundationMigrationTool.execute("clean","dev",backend));
        assertThrows(IllegalStateException.class, () -> FoundationMigrationTool.execute("migrate","prod",backend));
        verifyNoInteractions(backend);
    }
    @Test void fixedConfigurationCallsOnlyApprovedSetters() {
        for (Target target : Target.values()) {
            FluentConfiguration config = mock(FluentConfiguration.class);
            FoundationMigrationTool.applyFixedSettings(config,target);
            verify(config).createSchemas(false); verify(config).cleanDisabled(true);
            verify(config).baselineOnMigrate(false); verify(config).validateOnMigrate(true);
            verify(config).failOnMissingLocations(true); verify(config).outOfOrder(false);
            verify(config).encoding(StandardCharsets.UTF_8); verify(config).detectEncoding(false);
            verify(config).locations(MigrationSafetyValidator.LOCATION);
            verify(config).defaultSchema(target.schema); verify(config).schemas(target.schema);
            verify(config).table("flyway_schema_history"); verify(config).placeholderReplacement(false);
            verify(config).skipDefaultCallbacks(true); verify(config).connectRetries(0);
            verify(config).validateMigrationNaming(true);
            verifyNoMoreInteractions(config);
        }
    }
    @Test void configurationFailureDoesNotExposeCauseOrContinue() {
        FluentConfiguration config = mock(FluentConfiguration.class);
        when(config.createSchemas(false)).thenThrow(new IllegalStateException("fake-secret"));
        var error = assertThrows(IllegalStateException.class, () -> FoundationMigrationTool.applyFixedSettings(config,Target.TEST));
        assertEquals("MIGRATION_CONFIGURATION_FAILED", error.getMessage()); assertNull(error.getCause());
        verify(config).createSchemas(false); verifyNoMoreInteractions(config);
    }
    @Test void rejectsNullConfigurationOrTarget() {
        FluentConfiguration config = mock(FluentConfiguration.class);
        assertThrows(IllegalStateException.class, () -> FoundationMigrationTool.applyFixedSettings(null,Target.TEST));
        assertThrows(IllegalStateException.class, () -> FoundationMigrationTool.applyFixedSettings(config,null));
        verifyNoInteractions(config);
    }
}
