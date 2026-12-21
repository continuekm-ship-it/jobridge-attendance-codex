package jp.jobridge.attendance.config;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import jp.jobridge.attendance.model.User;
import jp.jobridge.attendance.model.UserStatus;
import jp.jobridge.attendance.repository.QrCredentialRepository;
import jp.jobridge.attendance.service.QrCredentialIssuer;
import jp.jobridge.attendance.service.QrCredentialService;
import jp.jobridge.attendance.service.QrTokenGenerator;

/** PORTFOLIO DEMO. The operator console's issue/reissue flow, reachable from the web. Same reads, same plan, same single write transaction. */
final class QrCredentialIssuerJdbc implements QrCredentialIssuer {
    private static final int TX_TIMEOUT_SECONDS = 5;
    private final ValidatingDataSource source;
    private final Clock clock;
    private final QrCredentialJdbcRepository repository;
    private final QrTokenGenerator tokens = new QrTokenGenerator();

    QrCredentialIssuerJdbc(ValidatingDataSource source, Clock clock, QrCredentialJdbcRepository repository) { this.source = source; this.clock = clock; this.repository = repository; }

    @Override public boolean available() { return true; }

    @Override public Held held(long userId) {
        try { return active(userId) == null ? Held.NONE : Held.ACTIVE; } catch (RuntimeException | SQLException failure) { return Held.UNKNOWN; }
    }

    @Override public Result issueOrReissue(long staffId, long authVersion, long userId) {
        try {
            User user = user(userId);
            if (user == null || staffId <= 0) return new Result(Status.REFUSED, null);
            var active = active(userId);
            var op = active == null ? QrCredentialRepository.Operation.ISSUE : QrCredentialRepository.Operation.REISSUE;
            String token = tokens.generate();
            var plan = new QrCredentialService().plan(op, user, active, staffId, clock.millis(), token);
            if (plan.decision() != QrCredentialService.Decision.READY) return new Result(Status.REFUSED, null);
            var result = repository.write(plan, authVersion);
            return switch (result.outcome()) {
                case COMMITTED -> new Result(op == QrCredentialRepository.Operation.ISSUE ? Status.ISSUED : Status.REISSUED, token);
                case UNKNOWN -> new Result(Status.UNKNOWN, null);
                default -> new Result(Status.REFUSED, null);
            };
        } catch (RuntimeException | SQLException failure) { return new Result(Status.UNKNOWN, null); }
    }

    private User user(long userId) throws SQLException {
        return source.inTransaction(TX_TIMEOUT_SECONDS, c -> {
            try (PreparedStatement ps = c.prepareStatement(UserJdbcSql.USER_READ)) {
                ps.setLong(1, userId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) return null;
                    String end = rs.getString("enrollment_end_date");
                    return new User(rs.getLong("id"), rs.getString("name"), rs.getString("name_kana"), LocalDate.parse(rs.getString("enrollment_start_date")),
                            end == null ? null : LocalDate.parse(end), UserStatus.valueOf(rs.getString("status")), rs.getLong("version"),
                            rs.getLong("created_at_epoch_ms"), rs.getLong("updated_at_epoch_ms"));
                }
            } catch (SQLException failure) { throw new IllegalStateException("READ_REJECTED"); }
        });
    }

    private QrCredentialRepository.Active active(long userId) throws SQLException {
        return source.inTransaction(TX_TIMEOUT_SECONDS, c -> {
            try (PreparedStatement ps = c.prepareStatement(QrCredentialJdbcSql.ACTIVE_LOCK)) {
                ps.setLong(1, userId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) return null;
                    var a = new QrCredentialRepository.Active(rs.getLong("id"), rs.getLong("user_id"), rs.getString("token_hash"), rs.getLong("issued_at_epoch_ms"));
                    return rs.next() ? null : a;
                }
            } catch (SQLException failure) { throw new IllegalStateException("READ_REJECTED"); }
        });
    }
}
