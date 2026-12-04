
package jp.jobridge.attendance.poc;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@Profile("poc & !poc-test")
@Order(1)
public class PocDatabaseRunner implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    public PocDatabaseRunner(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void run(ApplicationArguments args) {

        System.out.println("===== POC-03 DB CHECK START =====");

        // 1. Database version
        String version = jdbcTemplate.queryForObject(
                "SELECT VERSION()", String.class);

        // 2. Connected database
        String database = jdbcTemplate.queryForObject(
                "SELECT DATABASE()", String.class);

        // Prevent accidental access to another database
        if (!"jobridge_attendance_poc".equals(database)) {
            throw new IllegalStateException(
                    "Unexpected database: " + database);
        }

        // 3. Session SQL mode
        String sqlMode = jdbcTemplate.queryForObject(
                "SELECT @@SESSION.sql_mode", String.class);

        // 4. Strict mode
        Integer strictMode = jdbcTemplate.queryForObject(
                """
                SELECT (
                    FIND_IN_SET(
                        'STRICT_TRANS_TABLES',
                        @@SESSION.sql_mode
                    ) > 0
                    OR
                    FIND_IN_SET(
                        'STRICT_ALL_TABLES',
                        @@SESSION.sql_mode
                    ) > 0
                )
                """,
                Integer.class);

        // 5. Record count
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM poc_users",
                Long.class);

        // 6. Print results
        System.out.println("DB Version : " + version);
        System.out.println("Database   : " + database);
        System.out.println("SQL Mode   : " + sqlMode);
        System.out.println("Strict Mode: " + strictMode);
        System.out.println("User Count : " + count);

        // 7. Read test data
        jdbcTemplate.queryForList(
                """
                SELECT id, name, status, version
                FROM poc_users
                ORDER BY id
                """
        ).forEach(System.out::println);

        System.out.println("===== POC-03 DB CHECK END =====");
    }
}

