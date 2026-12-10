package jp.jobridge.attendance.config.migration;

import java.nio.charset.StandardCharsets;
import java.sql.Driver;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import jp.jobridge.attendance.config.DatabaseConnectionFactory;
import jp.jobridge.attendance.config.migration.MigrationSafetyValidator.Target;

/** Explicit migration entry point with an independent fixed refusal. */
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

    // Internal path for injected fixtures. The entry point never calls this method.
    static void executeVerified(String mode, String target, MigrationInput input) {
        executeVerified(mode, target, input, VerifiedMigrationResourceProvider::fromApplicationArtifact,
                FoundationMigrationTool::runFlyway);
    }

    record MigrationInput(String username, String password, String account, String version,
            String dataDirectory, Set<String> sqlModes, Driver driver) {
        MigrationInput {
            sqlModes = sqlModes == null ? Set.of() : Set.copyOf(sqlModes);
        }
        @Override public String toString() { return "MigrationInput"; }
    }

    @FunctionalInterface
    interface MigrationOperation {
        void run(MigrationSafetyValidator.Mode mode, Target target, DataSource source,
                VerifiedMigrationResourceProvider resources);
    }

    static void executeVerified(String mode, String target, MigrationInput input,
            Supplier<VerifiedMigrationResourceProvider> inventory, MigrationOperation backend) {
        var operation = MigrationSafetyValidator.mode(mode);
        var destination = MigrationSafetyValidator.target(target);
        if (input == null || inventory == null || backend == null) {
            throw MigrationSafetyValidator.rejected("MIGRATION_CONFIGURATION_INVALID");
        }
        MigrationSafetyValidator.checkInput(destination, destination.url(), input.username(), input.password());
        try {
            var resources = inventory.get();
            if (resources == null) {
                throw MigrationSafetyValidator.rejected("MIGRATION_RESOURCE_VERIFICATION_FAILED");
            }
            var request = new ConnectionRequest(target, destination.schema, input);
            DatabaseConnectionFactory.withMigrationSource(request, source ->
                    backend.run(operation, destination, source, resources));
        } catch (RuntimeException failure) {
            throw MigrationSafetyValidator.rejected("MIGRATION_FAILED");
        }
    }

    public static final class ConnectionRequest {
        private final String profile;
        private final String schema;
        private final MigrationInput input;

        private ConnectionRequest(String profile, String schema, MigrationInput input) {
            this.profile = profile;
            this.schema = schema;
            this.input = input;
        }

        public String profile() { return profile; }
        public String schema() { return schema; }
        public String username() { return input.username(); }
        public String password() { return input.password(); }
        public String account() { return input.account(); }
        public String version() { return input.version(); }
        public String dataDirectory() { return input.dataDirectory(); }
        public Set<String> sqlModes() { return input.sqlModes(); }
        public Driver driver() { return input.driver(); }
    }

    private static void runFlyway(MigrationSafetyValidator.Mode operation, Target target, DataSource source,
            VerifiedMigrationResourceProvider resources) {
        var configuration = Flyway.configure(FoundationMigrationTool.class.getClassLoader());
        applyFixedSettings(configuration, target);
        configuration.resourceProvider(resources);
        configuration.javaMigrationClassProvider(List::of);
        configuration.javaMigrations();
        configuration.callbacks(new Callback[0]);
        configuration.dataSource(source);
        var flyway = configuration.load();
        switch (operation) {
            case MIGRATE -> flyway.migrate();
            case VALIDATE -> flyway.validate();
        }
    }

    // Configure only a supplied object. Never load Flyway or supply a DataSource here.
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
