package jp.jobridge.attendance.config.migration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.slf4j.ILoggerFactory;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import jp.jobridge.attendance.config.migration.FoundationMigrationTool.EntryOperation;
import jp.jobridge.attendance.config.migration.FoundationMigrationTool.EntryPreparation;
import jp.jobridge.attendance.config.migration.FoundationMigrationTool.EntryResult;
import jp.jobridge.attendance.config.migration.FoundationMigrationTool.Terminal;

class C05MigrationEntryTests {
    private static final String[] APPROVED = {"--c05-t06", "--target=test"};

    @Test
    void c05Entry01_rejectsArgumentsAndMissingConsoleBeforeAnyPreparation() {
        Terminal terminal = mock();
        Supplier<EntryPreparation> prepare = mock();
        EntryOperation operation = mock();
        for (String[] arguments : new String[][]{null, {}, {"--c05-t06"},
                {"--c05-t06", "--target=dev"}, {"--c05-t06", "--target=prod"},
                {"--target=test", "--c05-t06"}, {"--c05-t06", "--target=test", "jdbc:fixture"},
                {"--c05-t07", "--target=test"}, {"--c05-t06", "--target=test", "secret-fixture"}}) {
            assertEquals("MIGRATION_NOT_APPROVED", assertThrows(IllegalStateException.class,
                    () -> FoundationMigrationTool.runEntry(arguments, terminal, prepare, operation)).getMessage());
        }
        assertEquals("C05_CONSOLE_REQUIRED", assertThrows(IllegalStateException.class,
                () -> FoundationMigrationTool.runEntry(APPROVED, null, prepare, operation)).getMessage());
        verifyNoInteractions(terminal, prepare, operation);
    }

    @ParameterizedTest
    @ValueSource(strings = {"VERSION", "DIRECTORY", "APPROVAL", "RESOURCE"})
    void c05Entry02_rejectsMissingPreconditionsBeforeCredentialsAndConnection(String missing) {
        Terminal terminal = mock();
        when(terminal.isTerminal()).thenReturn(true);
        when(terminal.line(anyString())).thenReturn("VERSION".equals(missing) ? "10.11.20" : "10.11.20-MariaDB",
                "DIRECTORY".equals(missing) ? "D:fixture" : "D:\\fixture\\",
                "APPROVAL".equals(missing) ? "approve" : "APPROVE C05 T06 BKP-C05-PRE");
        Supplier<EntryPreparation> prepare = mock();
        EntryOperation operation = mock();
        if ("RESOURCE".equals(missing)) when(prepare.get()).thenThrow(new IllegalStateException("fixture-secret"));
        assertThrows(IllegalStateException.class,
                () -> FoundationMigrationTool.runEntry(APPROVED, terminal, prepare, operation));
        verify(terminal, never()).password();
        verifyNoInteractions(operation);
        if (!"RESOURCE".equals(missing)) verifyNoInteractions(prepare);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void c05Entry03_readsPasswordOnceClearsItAndSanitizesFailures(boolean successful) {
        Terminal terminal = mock();
        when(terminal.isTerminal()).thenReturn(true);
        when(terminal.line(anyString())).thenReturn("10.11.20-MariaDB", "D:\\fixture\\",
                "APPROVE C05 T06 BKP-C05-PRE");
        var credential = "fixture-secret".toCharArray();
        when(terminal.password()).thenReturn(credential);
        var preparation = new EntryPreparation(null, null, null);
        Supplier<EntryPreparation> prepare = mock();
        when(prepare.get()).thenReturn(preparation);
        EntryOperation operation = mock();
        when(operation.run(any(), same(credential), same(preparation), same(terminal))).thenAnswer(invocation -> {
            assertArrayEquals("fixture-secret".toCharArray(), credential);
            var server = invocation.<FoundationMigrationTool.ServerExpectation>getArgument(0);
            assertEquals("10.11.20-MariaDB", server.version());
            assertEquals("D:\\fixture\\", server.dataDirectory());
            if (!successful) {
                var external = new IllegalStateException("C05_LOGGING_CONFIGURATION",
                        new IllegalArgumentException("fixture-secret"));
                external.addSuppressed(new IllegalStateException("fixture-secret"));
                throw external;
            }
            return new EntryResult(5, null);
        });
        if (successful) {
            assertEquals(new EntryResult(5, null), FoundationMigrationTool.runEntry(APPROVED, terminal, prepare, operation));
        } else {
            var failure = assertThrows(IllegalStateException.class,
                    () -> FoundationMigrationTool.runEntry(APPROVED, terminal, prepare, operation));
            assertEquals("C05_ENTRY_STOPPED", failure.getMessage());
            assertNull(failure.getCause());
            assertEquals(0, failure.getSuppressed().length);
        }
        assertArrayEquals(new char[credential.length], credential);
        var order = inOrder(prepare, terminal, operation);
        order.verify(terminal).isTerminal();
        order.verify(terminal, times(3)).line(anyString());
        order.verify(prepare).get();
        order.verify(terminal).password();
        order.verify(operation).run(any(), same(credential), same(preparation), same(terminal));
        order.verifyNoMoreInteractions();
    }

    @ParameterizedTest
    @ValueSource(strings = {"mariadb.logging.disable", "mariadb.logging.slf4j.enable",
            "mariadb.logging.fallback", "slf4j.provider", "logback.configurationFile",
            "logback.ContextSelector", "logback.statusListenerClass"})
    void c05Entry05_rejectsExternalLoggingBeforeCredentials(String property) {
        Terminal terminal = mock();
        when(terminal.isTerminal()).thenReturn(true);
        when(terminal.line(anyString())).thenReturn("10.11.20-MariaDB", "D:\\fixture\\",
                "APPROVE C05 T06 BKP-C05-PRE");
        EntryOperation operation = mock();
        Supplier<ILoggerFactory> loggerFactory = mock();

        var failure = assertThrows(IllegalStateException.class, () -> FoundationMigrationTool.runEntry(APPROVED,
                terminal, () -> {
                    var rejected = assertThrows(IllegalStateException.class,
                            () -> FoundationMigrationTool.requireSafeDriverLogging(
                                    name -> property.equals(name) ? "fixture-setting" : null, loggerFactory));
                    rejected.addSuppressed(new IllegalStateException("fixture-secret"));
                    throw rejected;
                }, operation));

        assertEquals("C05_LOGGING_CONFIGURATION", failure.getMessage());
        assertNull(failure.getCause());
        assertEquals(0, failure.getSuppressed().length);
        verify(terminal, never()).password();
        verifyNoInteractions(loggerFactory, operation);
    }

    @Test
    void c05Entry06_acceptsStandaloneInfoAndRejectsVerboseOrUnknownLogging() {
        var context = new LoggerContext();
        try {
            context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).setLevel(Level.INFO);
            assertDoesNotThrow(() -> FoundationMigrationTool.requireSafeDriverLogging(name -> null, () -> context));
            context.getLogger("org.mariadb.jdbc.client.impl.StandardClient").setLevel(Level.DEBUG);
            assertEquals("C05_LOGGING_CONFIGURATION", assertThrows(IllegalStateException.class,
                    () -> FoundationMigrationTool.requireSafeDriverLogging(name -> null, () -> context)).getMessage());
            ILoggerFactory unknown = mock();
            assertEquals("C05_LOGGING_CONFIGURATION", assertThrows(IllegalStateException.class,
                    () -> FoundationMigrationTool.requireSafeDriverLogging(name -> null, () -> unknown)).getMessage());
        } finally {
            context.stop();
        }
    }
}
