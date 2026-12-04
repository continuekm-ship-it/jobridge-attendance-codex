
package jp.jobridge.attendance.poc;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.SQLException;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE
)
@ActiveProfiles({"poc", "poc-test"})
class PocCrudIT {

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PlatformTransactionManager transactionManager;

    // Prevent accidental access to another database.
    @BeforeEach
    void checkDatabase() {
        assertEquals(
                "jobridge_attendance_poc",
                jdbc.queryForObject(
                        "SELECT DATABASE()", String.class));
    }

    // IT-CRUD-01
    @Test
    void crudTest() {

        rollbackTestExecution(() -> {

            String name = "POC-" + UUID.randomUUID();

            // INSERT
            assertEquals(1, insert(name, "ACTIVE", 1));

            // SELECT
            Long id = jdbc.queryForObject(
                    "SELECT id FROM poc_users WHERE name = ?",
                    Long.class, name);

            assertNotNull(id);

            assertEquals("ACTIVE", jdbc.queryForObject(
                    "SELECT status FROM poc_users WHERE id = ?",
                    String.class, id));

            // UPDATE
            assertEquals(1, jdbc.update("""
                    UPDATE poc_users
                    SET status = ?,
                        version = version + 1,
                        updated_at = ?
                    WHERE id = ?
                    """,
                    "INACTIVE",
                    System.currentTimeMillis(),
                    id));

            assertEquals("INACTIVE", jdbc.queryForObject(
                    "SELECT status FROM poc_users WHERE id = ?",
                    String.class, id));

            assertEquals(2L, jdbc.queryForObject(
                    "SELECT version FROM poc_users WHERE id = ?",
                    Long.class, id));

            // DELETE
            assertEquals(1, jdbc.update(
                    "DELETE FROM poc_users WHERE id = ?", id));

            assertEquals(0L, jdbc.queryForObject(
                    "SELECT COUNT(*) FROM poc_users WHERE id = ?",
                    Long.class, id));
        });
    }

    // IT-CRUD-02
    @Test
    void validNameLengthTest() {

        rollbackTestExecution(() -> {
            assertEquals(1,
                    insert("A".repeat(100), "ACTIVE", 1));
        });
    }

    // IT-CRUD-03
    @Test
    void invalidNameLengthTest() {

        rollbackTestExecution(() -> {

            DataAccessException exception = assertThrows(
                    DataAccessException.class,
                    () -> insert(
                            "A".repeat(101), "ACTIVE", 1));

            assertSqlErrorCode(exception, 1406);
        });
    }

    // IT-CRUD-04
    @Test
    void invalidStatusTest() {

        rollbackTestExecution(() -> {

            DataAccessException exception = assertThrows(
                    DataAccessException.class,
                    () -> insert(
                            "POC-STATUS", "INVALID", 1));

            assertSqlErrorCode(exception, 4025);
        });
    }

    // IT-CRUD-05
    @Test
    void invalidVersionTest() {

        rollbackTestExecution(() -> {

            DataAccessException exception = assertThrows(
                    DataAccessException.class,
                    () -> insert(
                            "POC-VERSION", "ACTIVE", 0));

            assertSqlErrorCode(exception, 4025);
        });
    }

    // IT-CRUD-06
    @Test
    void transactionRollbackTest() {

        var before = jdbc.queryForList(
                "SELECT * FROM poc_users ORDER BY id");

        rollbackTestExecution(() -> {

            assertEquals(1, insert(
                    "POC-ROLLBACK-" + UUID.randomUUID(),
                    "ACTIVE", 1));

            assertEquals(before.size() + 1L,
                    jdbc.queryForObject(
                            "SELECT COUNT(*) FROM poc_users",
                            Long.class));
        });

        var after = jdbc.queryForList(
                "SELECT * FROM poc_users ORDER BY id");

        assertEquals(before, after);
    }

    // Common INSERT operation.
    private int insert(
            String name, String status, long version) {

        long now = System.currentTimeMillis();

        return jdbc.update("""
                INSERT INTO poc_users
                    (name, status, version,
                     created_at, updated_at)
                VALUES (?, ?, ?, ?, ?)
                """,
                name, status, version, now, now);
    }

    // Execute each test inside a rollback-only transaction.
    private void rollbackTestExecution(Runnable action) {

        TransactionTemplate template =
                new TransactionTemplate(transactionManager);

        template.executeWithoutResult(tx -> {
            tx.setRollbackOnly();
            action.run();
        });
    }

    // Validate the actual MariaDB error code.
    private void assertSqlErrorCode(
            DataAccessException exception,
            int expectedCode) {

        SQLException sqlException = assertInstanceOf(
                SQLException.class,
                exception.getMostSpecificCause());

        assertEquals(
                expectedCode, sqlException.getErrorCode());
    }
}
