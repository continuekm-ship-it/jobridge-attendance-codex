package jp.jobridge.attendance.config;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** Rules for prepared operations. The application has no registered business SQL yet. */
final class ApprovedJdbcOperations {
    static final ApprovedJdbcOperations APPLICATION = new ApprovedJdbcOperations(Map.of());

    record Parameter(String setter, Class<?> type, Predicate<Object> condition) { }

    private final Map<String, List<Parameter>> templates;

    ApprovedJdbcOperations(Map<String, List<Parameter>> templates) {
        var copy = new java.util.HashMap<String, List<Parameter>>();
        templates.forEach((sql, parameters) -> copy.put(sql, List.copyOf(parameters)));
        this.templates = Map.copyOf(copy);
    }

    PreparedStatement prepare(Connection connection, String sql, ValidatingDataSource.Loan loan)
            throws SQLException {
        List<Parameter> parameters = sql == null ? null : templates.get(sql);
        if (parameters == null) {
            throw rejected();
        }
        try {
            PreparedStatement statement = connection.prepareStatement(sql);
            statement.setQueryTimeout(5);
            return new PreparedOperation(statement, parameters, loan).proxy();
        } catch (SQLException | RuntimeException failure) {
            throw loan.failed();
        }
    }

    static SQLFeatureNotSupportedException rejected() {
        return new SQLFeatureNotSupportedException("DATABASE_JDBC_OPERATION_REJECTED");
    }

    static int limitTimeout(int statementTimeout, long remainingMillis) throws SQLException {
        long remainingSeconds = remainingMillis / 1000;
        if (remainingSeconds < 1) {
            throw new java.sql.SQLTimeoutException("DATABASE_TRANSACTION_DEADLINE_REJECTED");
        }
        return (int) Math.min(statementTimeout, remainingSeconds);
    }

    private static final class PreparedOperation {
        private final PreparedStatement statement;
        private final List<Parameter> parameters;
        private final ValidatingDataSource.Loan loan;
        private final BitSet bound = new BitSet();
        private boolean closed;
        private int timeout = 5;

        PreparedOperation(PreparedStatement statement, List<Parameter> parameters,
                ValidatingDataSource.Loan loan) {
            this.statement = statement;
            this.parameters = parameters;
            this.loan = loan;
        }

        PreparedStatement proxy() {
            return PreparedStatement.class.cast(Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),
                    new Class<?>[]{PreparedStatement.class}, this::invoke));
        }

        private Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            synchronized (loan) {
                if (method.getDeclaringClass() == Object.class) {
                    return ValidatingDataSource.objectMethod(proxy, method, args);
                }
                String name = method.getName();
                if ("close".equals(name)) {
                    if (closed) return null;
                    closed = true;
                    return loan.returned() ? null : delegate(method, args);
                }
                loan.requireOpen();
                if ("isClosed".equals(name)) {
                    return closed;
                }
                if (closed) {
                    throw rejected();
                }
                switch (name) {
                    case "isWrapperFor": return false;
                    case "getConnection": return loan.business();
                    case "getQueryTimeout": return timeout;
                    case "setQueryTimeout":
                        int seconds = (int) args[0];
                        if (seconds <= 0 || seconds > timeout) throw rejected();
                        delegate(method, args);
                        timeout = seconds;
                        return null;
                    case "clearParameters":
                        delegate(method, args);
                        bound.clear();
                        return null;
                    case "executeQuery", "executeUpdate", "executeLargeUpdate", "execute":
                        if (method.getParameterCount() != 0 || bound.cardinality() != parameters.size()) {
                            throw rejected();
                        }
                        try (var execution = loan.admit()) {
                            int effective = loan.executionTimeout(timeout);
                            while (effective < timeout) {
                                try {
                                    statement.setQueryTimeout(effective);
                                } catch (SQLException | RuntimeException failure) {
                                    throw loan.failed();
                                }
                                timeout = effective;
                                effective = loan.executionTimeout(timeout);
                            }
                            execution.delegate();
                            var result = delegate(method, args);
                            return result instanceof ResultSet rows ? loan.rows(rows) : result;
                        }
                    case "getResultSet", "getGeneratedKeys":
                        var rows = (ResultSet) delegate(method, args);
                        return rows == null ? null : loan.rows(rows);
                    case "getUpdateCount", "getLargeUpdateCount":
                        return delegate(method, args);
                    default:
                        if (method.getParameterCount() != 2 || args == null
                                || !(args[0] instanceof Integer index) || index < 1 || index > parameters.size()) {
                            throw rejected();
                        }
                        var parameter = parameters.get(index - 1);
                        if (!name.equals(parameter.setter()) || !parameter.type().isInstance(args[1])
                                || !parameter.condition().test(args[1])) {
                            throw rejected();
                        }
                        delegate(method, args);
                        bound.set(index - 1);
                        return null;
                }
            }
        }

        private Object delegate(Method method, Object[] args) throws SQLException {
            try {
                return method.invoke(statement, args);
            } catch (ReflectiveOperationException | RuntimeException failure) {
                throw loan.failed();
            }
        }
    }
}
