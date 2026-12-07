package jp.jobridge.attendance.config;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.context.properties.source.IterableConfigurationPropertySource;
import org.springframework.core.env.Environment;
import org.springframework.core.env.PropertySource;

final class DatabaseConnectionValidator {

    private static final ConfigurationPropertyName DATASOURCE = name("spring.datasource");
    private static final ConfigurationPropertyName FLYWAY = name("spring.flyway");
    private static final ConfigurationPropertyName SQL_INIT = name("spring.sql.init");
    private static final ConfigurationPropertyName DB = name("jobridge.db");
    private static final List<String> CONNECTION_KEYS =
            List.of("jobridge.db.url", "jobridge.db.username", "jobridge.db.password");
    private static final List<String> FORBIDDEN_CONNECTION_KEYS = List.of(
            "spring.datasource.url", "spring.datasource.username", "spring.datasource.password",
            "spring.datasource.jndi-name", "spring.flyway.url", "spring.flyway.user", "spring.flyway.password",
            "spring.datasource.driver-class-name", "spring.datasource.type",
            "spring.datasource.hikari.jdbc-url", "spring.datasource.hikari.data-source-class-name",
            "spring.datasource.hikari.data-source-jndi", "spring.datasource.hikari.username",
            "spring.datasource.hikari.password", "spring.datasource.hikari.connection-init-sql",
            "spring.flyway.locations", "spring.flyway.init-sqls", "spring.flyway.schemas",
            "spring.sql.init.schema-locations", "spring.sql.init.data-locations");
    // 独立DBの承認までは、環境ごとの固定許可値を登録しない。
    private static final Map<String, AllowedConnection> ALLOWED_CONNECTIONS = Map.of();
    private static final Map<ConfigurationPropertyName, String> SAFE_SETTINGS = Map.of(
            name("spring.flyway.enabled"), "false",
            name("spring.flyway.clean-disabled"), "true",
            name("spring.flyway.baseline-on-migrate"), "false",
            name("spring.flyway.create-schemas"), "false",
            name("spring.flyway.validate-on-migrate"), "true",
            name("spring.flyway.fail-on-missing-locations"), "true",
            name("spring.sql.init.enabled"), "false",
            name("spring.sql.init.mode"), "never");
    private static final Pattern LOOPBACK_URL =
            Pattern.compile("jdbc:mariadb://127[.]0[.]0[.]1:([1-9][0-9]{0,4})/[a-zA-Z0-9_]+");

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
        AllowedConnection allowed = ALLOWED_CONNECTIONS.get(profile);
        require(allowed != null, Reason.POLICY_UNAPPROVED);
        try {
            validateConnection(allowed, environment.getProperty(CONNECTION_KEYS.get(0)),
                    environment.getProperty(CONNECTION_KEYS.get(1)),
                    environment.getProperty(CONNECTION_KEYS.get(2)));
        } catch (IllegalArgumentException exception) {
            throw new Rejected(Reason.MISSING_CONNECTION_SETTING);
        }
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
            } else if (source.getUnderlyingSource() instanceof PropertySource<?> properties) {
                rejectPresentKeys(properties, FORBIDDEN_CONNECTION_KEYS);
                if (databaseFree) {
                    rejectPresentKeys(properties, CONNECTION_KEYS);
                }
            }
        }
    }

    private static void rejectPresentKeys(PropertySource<?> source, List<String> keys) {
        for (String key : keys) {
            require(!source.containsProperty(key), Reason.FORBIDDEN_SETTING);
        }
    }

    static void validateConnection(AllowedConnection allowed, String url, String username, String password) {
        require(allowed != null && hasText(allowed.url()) && hasText(allowed.username()),
                Reason.POLICY_UNAPPROVED);
        require(hasText(url) && hasText(username) && hasText(password), Reason.MISSING_CONNECTION_SETTING);
        var match = LOOPBACK_URL.matcher(url);
        require(allowed.url().equals(url) && match.matches(), Reason.URL_NOT_ALLOWED);
        int port = Integer.parseInt(match.group(1));
        require(port != 3306 && port <= 65535, Reason.URL_NOT_ALLOWED);
        require(allowed.username().equals(username) && username.codePoints().noneMatch(Character::isWhitespace)
                && !"root".equalsIgnoreCase(username) && !username.equals(allowed.migrationUsername()),
                Reason.USERNAME_NOT_ALLOWED);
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
