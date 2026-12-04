
package jp.jobridge.attendance.poc;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE
)
@ActiveProfiles({"poc", "poc-test"})
class PocDatabaseIT {

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void databaseConnectionTest() {

        String version = jdbc.queryForObject(
                "SELECT VERSION()", String.class);

        assertNotNull(version);
        assertTrue(version.contains("MariaDB"));

        System.out.println("DB Version: " + version);
    }

    @Test
    void databaseNameTest() {

        String database = jdbc.queryForObject(
                "SELECT DATABASE()", String.class);

        assertEquals(
                "jobridge_attendance_poc", database);
    }

    @Test
    void strictModeTest() {

        Integer strictMode = jdbc.queryForObject(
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

        assertEquals(1, strictMode);
    }

    @Test
    void recordCountTest() {

        Long count = jdbc.queryForObject(
                """
                SELECT COUNT(*)
                FROM jobridge_attendance_poc.poc_users
                """,
                Long.class);

        assertEquals(3L, count);
    }

    @Test
    void japaneseTextTest() {

        String name = jdbc.queryForObject(
                """
                SELECT name
                FROM jobridge_attendance_poc.poc_users
                WHERE id = ?
                """,
                String.class,
                1L);

        assertEquals("テスト利用者A", name);
    }

    @Test
    void userStatusTest() {

        String status = jdbc.queryForObject(
                """
                SELECT status
                FROM jobridge_attendance_poc.poc_users
                WHERE id = ?
                """,
                String.class,
                3L);

        assertEquals("INACTIVE", status);
    }

    @Test
    void versionTest() {

        Long version = jdbc.queryForObject(
                """
                SELECT version
                FROM jobridge_attendance_poc.poc_users
                WHERE id = ?
                """,
                Long.class,
                1L);

        assertEquals(1L, version);
    }
}
