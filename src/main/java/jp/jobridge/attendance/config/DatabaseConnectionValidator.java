package jp.jobridge.attendance.config;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.context.properties.source.IterableConfigurationPropertySource;
import org.springframework.boot.env.RandomValuePropertySource;
import org.springframework.core.env.Environment;
import org.springframework.core.env.PropertySource.StubPropertySource;

final class DatabaseConnectionValidator {

    private static final ConfigurationPropertyName DATASOURCE = name("spring.datasource");
    private static final ConfigurationPropertyName FLYWAY = name("spring.flyway");
    private static final ConfigurationPropertyName SQL_INIT = name("spring.sql.init");
    private static final ConfigurationPropertyName DB = name("jobridge.db");
    private static final List<String> CONNECTION_KEYS =
            List.of("jobridge.db.url", "jobridge.db.username", "jobridge.db.password");
    private static final Map<ConfigurationPropertyName, String> SAFE_SETTINGS = Map.of(
            name("spring.flyway.enabled"), "false",
            name("spring.flyway.clean-disabled"), "true",
            name("spring.flyway.baseline-on-migrate"), "false",
            name("spring.flyway.create-schemas"), "false",
            name("spring.flyway.validate-on-migrate"), "true",
            name("spring.flyway.fail-on-missing-locations"), "true",
            name("spring.sql.init.enabled"), "false",
            name("spring.sql.init.mode"), "never");
    private static final Pattern LOOPBACK_URL = Pattern.compile("jdbc:mariadb://127[.]0[.]0[.]1:3307/[a-zA-Z0-9_]+");
    static final String CD_SCHEMA = "jobridge_attendance_cd_it";
    static final String CD_URL = "jdbc:mariadb://127.0.0.1:3307/" + CD_SCHEMA;
    static final String CD_APP = "jobridge_cd_it_app";
    static final String CD_VERIFY = "jobridge_cd_it_verify";

    void validate(Environment environment) {
        String profile = resolveProfile(environment);
        boolean databaseFree = "default".equals(profile) || "unit".equals(profile);
        validateSettings(environment, databaseFree);
        if (databaseFree) {
            for (String key : CONNECTION_KEYS) {
                require(!environment.containsProperty(key), Reason.FORBIDDEN_SETTING);
            }
            return;
        }
        throw new Rejected(Reason.POLICY_UNAPPROVED);
    }

    private static String resolveProfile(Environment environment) {
        String[] active = environment.getActiveProfiles();
        String[] defaults = environment.getDefaultProfiles();
        require(defaults.length == 1 && "default".equals(defaults[0]), Reason.INVALID_PROFILE);
        if (active.length == 0) {
            return "default";
        }
        require(active.length == 1 && List.of("unit", "dev", "test").contains(active[0]),
                Reason.INVALID_PROFILE);
        return active[0];
    }

    private static void validateSettings(Environment environment, boolean databaseFree) {
        try {
            validateSettingNames(environment, databaseFree);
            Binder binder = Binder.get(environment);
            for (var setting : SAFE_SETTINGS.entrySet()) {
                String value = binder.bind(setting.getKey(), Bindable.of(String.class)).orElse(null);
                require(value == null || setting.getValue().equalsIgnoreCase(value), Reason.FORBIDDEN_SETTING);
            }
        } catch (RuntimeException exception) {
            // 設定解決時の例外には入力値が含まれ得るため、原因例外を公開しない。
            throw new Rejected(Reason.FORBIDDEN_SETTING);
        }
    }

    private static void validateSettingNames(Environment environment, boolean databaseFree) {
        for (var source : ConfigurationPropertySources.get(environment)) {
            if (source instanceof IterableConfigurationPropertySource properties) {
                for (var property : properties) {
                    boolean forbidden = within(property, DATASOURCE)
                            || (within(property, DB) && (databaseFree
                                    || !CONNECTION_KEYS.stream().map(DatabaseConnectionValidator::name)
                                            .anyMatch(property::equals)))
                            || ((within(property, FLYWAY) || within(property, SQL_INIT))
                                    && !SAFE_SETTINGS.containsKey(property));
                    require(!forbidden, Reason.FORBIDDEN_SETTING);
                }
            } else {
                Object underlying = source.getUnderlyingSource();
                // Boot publishes synthetic random.* values, and servlet stubs contain no properties.
                require(underlying != null && (underlying.getClass() == RandomValuePropertySource.class
                        || underlying.getClass() == StubPropertySource.class), Reason.FORBIDDEN_SETTING);
            }
        }
    }

    static void validateConnection(AllowedConnection allowed, String url, String username, String password) {
        validateConnection(allowed, url, username, password, DatabaseEnvironment.HOME);
    }

    static void validateConnection(AllowedConnection allowed, String url, String username, String password,
            DatabaseEnvironment environment) {
        require(allowed != null && hasText(allowed.url()) && hasText(allowed.username()) && environment != null,
                Reason.POLICY_UNAPPROVED);
        require(hasText(url) && hasText(username) && hasText(password), Reason.MISSING_CONNECTION_SETTING);
        boolean validUrl = environment == DatabaseEnvironment.HOME ? LOOPBACK_URL.matcher(url).matches()
                : DatabaseEnvironment.SCHOOL.url("test").equals(url);
        require(allowed.url().equals(url) && validUrl && !CD_URL.equals(url), Reason.URL_NOT_ALLOWED);
        require(allowed.username().equals(username) && username.codePoints().noneMatch(Character::isWhitespace)
                && !"root".equalsIgnoreCase(username) && !username.equals(allowed.migrationUsername())
                && !CD_APP.equals(username) && !CD_VERIFY.equals(username)
                && (environment == DatabaseEnvironment.HOME || "jobridge_test_migrator".equals(username)),
                Reason.USERNAME_NOT_ALLOWED);
    }

    static void validateCdConnection(String url, String username, String password, boolean verify) {
        require(CD_URL.equals(url), Reason.URL_NOT_ALLOWED);
        require((verify ? CD_VERIFY : CD_APP).equals(username), Reason.USERNAME_NOT_ALLOWED);
        require(hasText(password), Reason.MISSING_CONNECTION_SETTING);
    }

    private static boolean within(ConfigurationPropertyName property, ConfigurationPropertyName prefix) {
        return prefix.equals(property) || prefix.isAncestorOf(property);
    }

    private static ConfigurationPropertyName name(String value) {
        return ConfigurationPropertyName.of(value);
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static void require(boolean condition, Reason reason) {
        if (!condition) {
            throw new Rejected(reason);
        }
    }

    record AllowedConnection(String url, String username, String migrationUsername) {
    }

    enum Reason {
        INVALID_PROFILE, FORBIDDEN_SETTING, POLICY_UNAPPROVED, MISSING_CONNECTION_SETTING,
        URL_NOT_ALLOWED, USERNAME_NOT_ALLOWED
    }

    static final class Rejected extends IllegalStateException {
        Rejected(Reason reason) {
            super(reason.name());
        }
    }
}
