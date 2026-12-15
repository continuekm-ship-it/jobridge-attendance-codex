package jp.jobridge.attendance.config;

import java.sql.Driver;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import jp.jobridge.attendance.model.StaffRole;

/** Read-side evidence from the independently authenticated verification account. */
final class Imp02CdDatabaseVerification implements AutoCloseable {
    record Staff(long id, String login, String name, StaffRole role, boolean active, boolean forced,
                 int failures, Long lockedUntil, long authVersion, long version) { }
    record Audit(long id, String operation, String result, String reason) { }

    private final ValidatingDataSource source;

    Imp02CdDatabaseVerification(String password, Driver driver) {
        source = DatabaseConnectionFactory.prepareImp02CdVerifier(password, driver);
    }

    void checkConnection() throws SQLException {
        try (var connection = source.getConnection()) {
            require(!connection.isClosed());
        }
    }

    void requireEmpty() throws SQLException {
        require(staffCount() == 0 && scalar(DatabaseConnectionFactory.CD_VERIFY_AUDIT_COUNT) == 0);
    }

    long staffCount() throws SQLException { return scalar(DatabaseConnectionFactory.CD_VERIFY_STAFF_COUNT); }
    long adminCount() throws SQLException { return scalar(DatabaseConnectionFactory.CD_VERIFY_ADMIN_COUNT); }
    long auditCount() throws SQLException { return scalar(DatabaseConnectionFactory.CD_VERIFY_AUDIT_COUNT); }
    long watermark() throws SQLException { return scalar(DatabaseConnectionFactory.CD_VERIFY_WATERMARK); }

    Optional<Staff> find(String login) throws SQLException {
        try (var connection = source.getConnection();
                var statement = connection.prepareStatement(DatabaseConnectionFactory.CD_VERIFY_STAFF)) {
            statement.setString(1, login);
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) return Optional.empty();
                long id = integer(rows, 1);
                String foundLogin = rows.getString(2);
                String name = rows.getString(3);
                StaffRole role = StaffRole.valueOf(rows.getString(4));
                long lock = rows.getLong(8);
                Long lockedUntil = rows.wasNull() ? null : lock;
                var staff = new Staff(id, foundLogin, name, role, flag(rows, 5), flag(rows, 6),
                        Math.toIntExact(integer(rows, 7)), lockedUntil, integer(rows, 9), integer(rows, 10));
                require(id > 0 && login.equals(foundLogin) && name != null && staff.authVersion() > 0
                        && staff.version() > 0 && staff.failures() >= 0 && !rows.next());
                return Optional.of(staff);
            }
        }
    }

    List<Audit> auditAfter(long cursor, long target, long actor) throws SQLException {
        var records = new ArrayList<Audit>();
        try (var connection = source.getConnection();
                var statement = connection.prepareStatement(DatabaseConnectionFactory.CD_VERIFY_AUDIT)) {
            bindAudit(statement, cursor, target, actor);
            try (var rows = statement.executeQuery()) {
                long previous = cursor;
                while (rows.next()) {
                    long id = integer(rows, 1);
                    require(id > previous && records.size() < 32);
                    records.add(new Audit(id, rows.getString(2), rows.getString(3), rows.getString(4)));
                    previous = id;
                }
            }
        }
        return List.copyOf(records);
    }

    private static void bindAudit(PreparedStatement statement, long cursor, long target, long actor)
            throws SQLException {
        statement.setLong(1, cursor);
        statement.setString(2, Long.toString(target));
        statement.setLong(3, actor);
    }

    private long scalar(String fixedSql) throws SQLException {
        try (var connection = source.getConnection(); var statement = connection.prepareStatement(fixedSql);
                var rows = statement.executeQuery()) {
            require(rows.next());
            long value = integer(rows, 1);
            require(value >= 0 && !rows.next());
            return value;
        }
    }

    private static boolean flag(ResultSet rows, int index) throws SQLException {
        long value = integer(rows, index);
        require(value == 0 || value == 1);
        return value == 1;
    }

    private static long integer(ResultSet rows, int index) throws SQLException {
        long value = rows.getLong(index);
        require(!rows.wasNull());
        return value;
    }

    static void require(boolean condition) throws SQLException {
        if (!condition) throw new SQLException("IMP02CD_VERIFICATION_REJECTED");
    }

    @Override public void close() { DatabaseConnectionFactory.closeImp02CdVerifier(source); }
}
