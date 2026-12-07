package jp.jobridge.attendance.config.migration;

import java.nio.charset.StandardCharsets;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import jp.jobridge.attendance.config.migration.MigrationSafetyValidator.Target;

/** Explicit migration entry point. C-02A has no live migration backend. */
public final class FoundationMigrationTool {
    private FoundationMigrationTool() { }

    public static void main(String[] args) {
        // Do not read credentials or initialize Flyway before separate approval.
        throw MigrationSafetyValidator.rejected("MIGRATION_NOT_APPROVED");
    }

    // An independent fixed refusal; even valid input cannot invoke the supplied backend.
    static void execute(String mode, String target, Runnable backend) {
        MigrationSafetyValidator.mode(mode);
        MigrationSafetyValidator.target(target);
        throw MigrationSafetyValidator.rejected("MIGRATION_NOT_APPROVED");
    }

    // Configure only a supplied object. Never load Flyway or supply a DataSource here.
    // Live resource provider, callback discovery, permissions and telemetry require C-02B review.
    static void applyFixedSettings(FluentConfiguration config, Target target) {
        if (config == null || target == null) {
            throw MigrationSafetyValidator.rejected("MIGRATION_CONFIGURATION_INVALID");
        }
        try {
            config.createSchemas(false);
            config.cleanDisabled(true);
            config.baselineOnMigrate(false);
            config.validateOnMigrate(true);
            config.failOnMissingLocations(true);
            config.outOfOrder(false);
            config.encoding(StandardCharsets.UTF_8);
            config.detectEncoding(false);
            config.locations(MigrationSafetyValidator.LOCATION);
            config.defaultSchema(target.schema);
            config.schemas(target.schema);
            config.table("flyway_schema_history");
            config.placeholderReplacement(false);
            config.skipDefaultCallbacks(true);
            config.connectRetries(0);
            config.validateMigrationNaming(true);
        } catch (RuntimeException ex) {
            throw MigrationSafetyValidator.rejected("MIGRATION_CONFIGURATION_FAILED");
        }
    }
}
