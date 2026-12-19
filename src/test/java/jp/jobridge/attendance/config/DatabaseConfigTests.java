package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import javax.sql.DataSource;

import com.zaxxer.hikari.HikariDataSource;
import jp.jobridge.attendance.repository.AuthenticationStateRepository;
import jp.jobridge.attendance.repository.StaffManagementRepository;
import jp.jobridge.attendance.repository.StaffRepository;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.condition.ConditionEvaluationReport;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.init.DataSourceScriptDatabaseInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import jp.jobridge.attendance.JobridgeAttendanceApplication;
import jp.jobridge.attendance.config.DatabaseConnectionValidator.Reason;
import jp.jobridge.attendance.config.DatabaseConnectionValidator.Rejected;

public class DatabaseConfigTests {
    private static final String FAKE_SECRET = "fake-secret-for-db-validation";

    @Test
    void unitContextHasNoDatabaseInfrastructure() {
        try (var context = application().run("--spring.profiles.active=unit")) {
            assertEquals(List.of("unit"), List.of(context.getEnvironment().getActiveProfiles()));
            assertDatabaseInfrastructureAbsent(context);
            assertBusinessWiringAbsent(context);
        }
    }

    public static void assertDatabaseInfrastructureAbsent(ConfigurableApplicationContext context) {
        for (Class<?> type : List.of(DataSource.class, HikariDataSource.class, Flyway.class,
                DataSourceScriptDatabaseInitializer.class, JdbcTemplate.class, PlatformTransactionManager.class)) {
            assertEquals(0, context.getBeanNamesForType(type, true, false).length, type.getName());
        }
        var exclusions = ConditionEvaluationReport.get(context.getBeanFactory()).getExclusions();
        assertTrue(exclusions.containsAll(List.of(
                "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
                "org.springframework.boot.jdbc.autoconfigure.DataSourceInitializationAutoConfiguration",
                "org.springframework.boot.jdbc.autoconfigure.JndiDataSourceAutoConfiguration",
                "org.springframework.boot.jdbc.autoconfigure.XADataSourceAutoConfiguration",
                "org.springframework.boot.transaction.jta.autoconfigure.JtaAutoConfiguration",
                "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration")));
        assertEquals("false", context.getEnvironment().getProperty("spring.flyway.enabled"));
        assertEquals("never", context.getEnvironment().getProperty("spring.sql.init.mode"));
    }

    private static void assertBusinessWiringAbsent(ConfigurableApplicationContext context) {
        for (Class<?> type : List.of(Imp02CdSpringConfiguration.class, DatabaseConnectionFactory.Imp02CdBusiness.class,
                StaffRepository.class, AuthenticationStateRepository.class, StaffManagementRepository.class)) {
            assertEquals(0, context.getBeanNamesForType(type, true, false).length, type.getName());
        }
    }

    @ParameterizedTest
    @MethodSource("rejectedSettings")
    void unsafeConfigurationFailsBeforeBeanCreation(Reason reason, String[] args) {
        assertRejected(application(), reason, args);
    }

    @ParameterizedTest
    @MethodSource("unsafeEnvironmentOverrides")
    void rejectsUnsafeEnvironmentOverridesBeforeBeanCreation(String name, String value) {
        var source = new SystemEnvironmentPropertySource("review-systemEnvironment", Map.of(name, value));
        assertRejected(isolatedApplication(source), Reason.FORBIDDEN_SETTING);
        assertRejected(isolatedApplication(source), Reason.FORBIDDEN_SETTING, "--spring.profiles.active=unit");
    }

    static Stream<Arguments> unsafeEnvironmentOverrides() {
        return Stream.of(
                Arguments.of("SPRING_DATASOURCE_URL", "jdbc:mariadb://127.0.0.1:3307/fake_db"),
                Arguments.of("SPRING_FLYWAY_ENABLED", "true"),
                Arguments.of("SPRING_FLYWAY_CLEANDISABLED", "false"),
                Arguments.of("SPRING_FLYWAY_BASELINEONMIGRATE", "true"),
                Arguments.of("SPRING_FLYWAY_CREATESCHEMAS", "true"),
                Arguments.of("SPRING_FLYWAY_VALIDATEONMIGRATE", "false"),
                Arguments.of("SPRING_FLYWAY_FAILONMISSINGLOCATIONS", "false"),
                Arguments.of("SPRING_SQL_INIT_ENABLED", "true"),
                Arguments.of("SPRING_SQL_INIT_MODE", "always"),
                Arguments.of("SPRING_SQL_INIT_MODE", "${unresolved.fake.setting:" + FAKE_SECRET + "}"),
                Arguments.of("JOBRIDGE_DB_URL", "jdbc:mariadb://127.0.0.1:3307/fake_db"),
                Arguments.of("JOBRIDGE_DB_PASSWORD", FAKE_SECRET));
    }

    @Test
    void commandLineSafetyValueTakesPrecedenceOverTheFakeEnvironment() {
        var source = new SystemEnvironmentPropertySource("review-systemEnvironment",
                Map.of("SPRING_FLYWAY_CLEANDISABLED", "false"));
        try (var context = isolatedApplication(source).run("--spring.flyway.clean-disabled=true")) {
            assertDatabaseInfrastructureAbsent(context);
        }
    }

    @Test
    void rejectsAnUnresolvedSafetyPlaceholder() {
        var source = new SystemEnvironmentPropertySource("review-systemEnvironment",
                Map.of("SPRING_FLYWAY_CLEANDISABLED", "${" + FAKE_SECRET + "}"));
        assertRejected(isolatedApplication(source), Reason.FORBIDDEN_SETTING);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "spring.datasource.url", "spring.datasource.username", "spring.datasource.password",
        "spring.datasource.jndi-name", "spring.flyway.url", "spring.flyway.user", "spring.flyway.password",
        "jobridge.db.url", "jobridge.db.username", "jobridge.db.password"
    })
    void rejectsKnownKeysInNonEnumerableSourcesWithoutReadingTheirValues(String key) {
        var reads = new AtomicInteger();
        var source = new PropertySource<>("review-non-enumerable") {
            @Override
            public boolean containsProperty(String name) {
                return key.equals(name);
            }

            @Override
            public Object getProperty(String name) {
                if (key.equals(name)) {
                    reads.incrementAndGet();
                    return FAKE_SECRET;
                }
                return null;
            }
        };
        assertRejected(isolatedApplication(source), Reason.FORBIDDEN_SETTING);
        assertEquals(0, reads.get());
    }

    private static SpringApplicationBuilder isolatedApplication(PropertySource<?> source) {
        var environment = new StandardEnvironment() {
            @Override
            protected void customizePropertySources(MutablePropertySources sources) {
                sources.addLast(source);
            }
        };
        return application().environment(environment);
    }

    private static void assertRejected(SpringApplicationBuilder builder, Reason reason, String... args) {
        var calls = new AtomicInteger();
        var application = builder.initializers(context ->
                ((GenericApplicationContext) context).registerBean("databaseFactoryProbe", Object.class, () -> {
                    calls.incrementAndGet();
                    return new Object();
                }, definition -> definition.setLazyInit(false)));

        RuntimeException failure = assertThrows(RuntimeException.class, () -> application.run(args));
        Throwable cause = failure;
        while (cause.getCause() != null && !(cause instanceof Rejected)) {
            cause = cause.getCause();
        }
        assertTrue(cause instanceof Rejected, () -> "Unexpected failure type: " + failure.getClass().getName());
        assertEquals(reason.name(), cause.getMessage());
        for (Throwable error = failure; error != null; error = error.getCause()) {
            assertTrue(error.getMessage() == null || !error.getMessage().contains(FAKE_SECRET));
        }
        assertEquals(0, calls.get());
    }

    static Stream<Arguments> rejectedSettings() {
        return Stream.of(
                scenario(Reason.POLICY_UNAPPROVED, "--spring.profiles.active=dev"),
                scenario(Reason.POLICY_UNAPPROVED, "--spring.profiles.active=test",
                        "--jobridge.db.url=jdbc:mariadb://127.0.0.1:3307/fake_db"),
                scenario(Reason.INVALID_PROFILE, "--spring.profiles.active=prod"),
                scenario(Reason.INVALID_PROFILE, "--spring.profiles.active=unknown"),
                scenario(Reason.INVALID_PROFILE, "--spring.profiles.active=dev,test"),
                scenario(Reason.INVALID_PROFILE, "--spring.profiles.active=unit,dev"),
                scenario(Reason.INVALID_PROFILE, "--spring.profiles.active=default,unit"),
                scenario(Reason.INVALID_PROFILE, "--spring.profiles.active=unit", "--spring.profiles.group.unit=dev"),
                scenario(Reason.INVALID_PROFILE, "--spring.profiles.active=unit", "--spring.profiles.include=test"),
                scenario(Reason.INVALID_PROFILE, "--spring.profiles.default=dev"),
                scenario(Reason.FORBIDDEN_SETTING, "--jobridge.db.password="),
                scenario(Reason.FORBIDDEN_SETTING, "--spring.profiles.active=unit", "--jobridge.db.username=fake"),
                scenario(Reason.FORBIDDEN_SETTING, "--spring.datasource.hikari.maximum-pool-size=4"),
                scenario(Reason.FORBIDDEN_SETTING, "--spring.datasource.jndi-name=java:comp/env/jdbc/fake"),
                scenario(Reason.FORBIDDEN_SETTING, "--spring.flyway.url=jdbc:mariadb://127.0.0.1:3307/fake_db"),
                scenario(Reason.FORBIDDEN_SETTING, "--spring.flyway.enabled=true"),
                scenario(Reason.FORBIDDEN_SETTING, "--spring.flyway.clean-disabled=false"),
                scenario(Reason.FORBIDDEN_SETTING, "--spring.sql.init.mode=always"),
                scenario(Reason.FORBIDDEN_SETTING, "--spring.sql.init.enabled=true"),
                scenario(Reason.FORBIDDEN_SETTING, "--spring.main.lazy-initialization=true",
                        "--spring.flyway.enabled=true"));
    }

    private static Arguments scenario(Reason reason, String... args) {
        return Arguments.of(reason, args);
    }

    private static SpringApplicationBuilder application() {
        return new SpringApplicationBuilder(JobridgeAttendanceApplication.class)
                .web(WebApplicationType.NONE)
                .properties("spring.main.banner-mode=off", "logging.level.root=off");
    }
    @Test
    void defaultContextHasNoDatabaseInfrastructure() {
        var noOverrides = new org.springframework.core.env.MapPropertySource("default-fixture", Map.of());
        try (var context = isolatedApplication(noOverrides).run()) {
            assertEquals(0, context.getEnvironment().getActiveProfiles().length);
            assertDatabaseInfrastructureAbsent(context);
            assertBusinessWiringAbsent(context);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"spring.datasource.driver-class-name", "spring.datasource.hikari.jdbc-url",
            "spring.datasource.hikari.connection-init-sql", "spring.flyway.locations",
            "spring.sql.init.schema-locations", "spring.flyway.unknown-option"})
    void rejectsAdditionalNonEnumerableConnectionKeys(String key) {
        rejectsKnownKeysInNonEnumerableSourcesWithoutReadingTheirValues(key);
    }
}
