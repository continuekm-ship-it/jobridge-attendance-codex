
package jp.jobridge.attendance.poc;

import java.sql.SQLException;
import java.util.UUID;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@Profile("poc & !poc-test")
@Order(2)
public class PocCrudRunner implements ApplicationRunner {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactionTemplate;

    public PocCrudRunner(
            JdbcTemplate jdbc,
            PlatformTransactionManager transactionManager) {

        this.jdbc = jdbc;
        this.transactionTemplate =
                new TransactionTemplate(transactionManager);
    }

    @Override
    public void run(ApplicationArguments args) {

        System.out.println("===== POC-03 CRUD CHECK START =====");

        String database = jdbc.queryForObject(
                "SELECT DATABASE()", String.class);

        if (!"jobridge_attendance_poc".equals(database)) {
            throw new IllegalStateException(
                    "Unexpected database: " + database);
        }

        var before = jdbc.queryForList(
                "SELECT * FROM poc_users ORDER BY id");

        long now = System.currentTimeMillis();

        String testName = "POC-" + UUID.randomUUID();

        transactionTemplate.executeWithoutResult(tx -> {

            // Always roll back test data.
            tx.setRollbackOnly();

            // 1. INSERT
            int inserted = jdbc.update("""
                    INSERT INTO poc_users
                        (name, status, created_at, updated_at)
                    VALUES (?, ?, ?, ?)
                    """,
                    testName, "ACTIVE", now, now);

            check(inserted == 1, "INSERT");

            // 2. SELECT
            Long id = jdbc.queryForObject("""
                    SELECT id FROM poc_users
                    WHERE name = ?
                    """, Long.class, testName);

            String status = jdbc.queryForObject("""
                    SELECT status FROM poc_users
                    WHERE id = ?
                    """, String.class, id);

            check("ACTIVE".equals(status), "SELECT");

            // 3. UPDATE
            int updated = jdbc.update("""
                    UPDATE poc_users
                    SET status = ?,
                        version = version + 1,
                        updated_at = ?
                    WHERE id = ?
                    """,
                    "INACTIVE",
                    System.currentTimeMillis(),
                    id);

            check(updated == 1, "UPDATE");

            String updatedStatus = jdbc.queryForObject("""
                    SELECT status FROM poc_users
                    WHERE id = ?
                    """, String.class, id);

            Long version = jdbc.queryForObject("""
                    SELECT version FROM poc_users
                    WHERE id = ?
                    """, Long.class, id);

            check("INACTIVE".equals(updatedStatus)
                    && Long.valueOf(2).equals(version),
                    "UPDATE VALUE");

            // 4. DELETE (test record only)
            int deleted = jdbc.update("""
                    DELETE FROM poc_users
                    WHERE id = ?
                    """, id);

            check(deleted == 1, "DELETE");

            Long remaining = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM poc_users
                    WHERE id = ?
                    """, Long.class, id);

            check(Long.valueOf(0).equals(remaining),
                    "DELETE VALUE");

            // 5. Strict mode test
            expectRejected(
                    "STRICT MODE",
                    "A".repeat(101),
                    "ACTIVE",
                    1,
                    now,
                    1406);

            // 6. Status CHECK constraint
            expectRejected(
                    "STATUS CHECK",
                    testName,
                    "INVALID",
                    1,
                    now,
                    4025);

            // 7. Version CHECK constraint
            expectRejected(
                    "VERSION CHECK",
                    testName,
                    "ACTIVE",
                    0,
                    now,
                    4025);

            // 8. Insert a record to verify rollback.
            int rollbackTarget = jdbc.update("""
                    INSERT INTO poc_users
                        (name, status, created_at, updated_at)
                    VALUES (?, ?, ?, ?)
                    """,
                    testName, "ACTIVE", now, now);

            check(rollbackTarget == 1, "ROLLBACK TARGET");

            Long count = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM poc_users",
                    Long.class);

            check(Long.valueOf(before.size() + 1L)
                    .equals(count),
                    "BEFORE ROLLBACK");

        });

        // Verify data after rollback.
        var after = jdbc.queryForList(
                "SELECT * FROM poc_users ORDER BY id");

        check(before.equals(after), "ROLLBACK");

        System.out.println("Final User Count: " + after.size());
        System.out.println("===== POC-03 CRUD CHECK END =====");
    }

    private void expectRejected(
            String label,
            String name,
            String status,
            long version,
            long now,
            int expectedErrorCode) {

        try {

            jdbc.update("""
                    INSERT INTO poc_users
                        (name, status, version,
                         created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?)
                    """,
                    name, status, version, now, now);

        } catch (DataAccessException e) {

            Throwable cause = e.getMostSpecificCause();

            if (cause instanceof SQLException sqlException
                    && sqlException.getErrorCode()
                            == expectedErrorCode) {

                System.out.println("[PASS] " + label
                        + " (error code: "
                        + expectedErrorCode + ")");

                return;
            }

            throw e;
        }

        throw new IllegalStateException(
                "[FAIL] " + label
                + ": invalid data was accepted");
    }

    private void check(boolean condition, String label) {

        if (!condition) {
            throw new IllegalStateException(
                    "[FAIL] " + label);
        }

        System.out.println("[PASS] " + label);
    }
}
