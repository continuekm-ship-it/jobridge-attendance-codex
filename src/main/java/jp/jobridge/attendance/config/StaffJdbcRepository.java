package jp.jobridge.attendance.config;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import jp.jobridge.attendance.dto.StaffSummary;
import jp.jobridge.attendance.dto.StaffManagementResult.Listing;
import jp.jobridge.attendance.dto.StaffManagementResult.Status;
import jp.jobridge.attendance.repository.StaffManagementRepository;
import jp.jobridge.attendance.repository.StaffManagementRepository.Action;
import jp.jobridge.attendance.repository.StaffManagementRepository.Command;
import jp.jobridge.attendance.repository.StaffManagementRepository.ReactivationPreparation;
import jp.jobridge.attendance.service.StaffManagementPolicy;
import jp.jobridge.attendance.model.LoginAttemptState;
import jp.jobridge.attendance.model.StaffAccount;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.repository.AuthenticationStateRepository;
import jp.jobridge.attendance.repository.StaffRepository;
import jp.jobridge.attendance.security.LoginAttemptPolicy;
import jp.jobridge.attendance.security.StaffPrincipal;

/** Unwired IMP-02C implementation candidate. No connection factory or Spring registration. */
final class StaffJdbcRepository implements StaffRepository, AuthenticationStateRepository, StaffManagementRepository {
    private static final int TX_TIMEOUT_SECONDS = 5;
    private final ValidatingDataSource source;
    private final Clock clock;
    private final LoginAttemptPolicy attempts = new LoginAttemptPolicy();

    StaffJdbcRepository(ValidatingDataSource source, Clock clock) {
        this.source = Objects.requireNonNull(source);
        this.clock = Objects.requireNonNull(clock);
    }

    @Override public Optional<StaffAccount> findById(long id) {
        if (id <= 0) throw rejected();
        return read(c -> {
            var result = find(c, StaffJdbcSql.BY_ID, ps -> ps.setLong(1, id));
            if (result.isPresent() && result.get().id() != id) throw rejected();
            return result;
        });
    }
    @Override public Optional<StaffAccount> findByLoginId(String loginId) {
        if (loginId == null || !loginId.matches("[a-z0-9._-]{1,64}")) throw rejected();
        return read(c -> {
            var result = find(c, StaffJdbcSql.BY_LOGIN, ps -> ps.setString(1, loginId));
            if (result.isPresent() && !result.get().loginId().equals(loginId)) throw rejected();
            return result;
        });
    }
    @Override public List<StaffSummary> findAllSummaries() {
        return read(c -> {
            List<StaffSummary> result = new ArrayList<>();
            try (var ps = c.prepareStatement(StaffJdbcSql.SUMMARIES); var rs = ps.executeQuery()) {
                while (rs.next()) result.add(new StaffSummary(requiredLong(rs, "id"), rs.getString("login_id"),
                        rs.getString("name"), StaffRole.valueOf(rs.getString("role")),
                        flag(rs, "is_active"), requiredLong(rs, "version")));
                return List.copyOf(result);
            } catch (SQLException | RuntimeException failure) { throw rejected(); }
        });
    }

    @Override public LoginCompletion completeLogin(long id, long expected, boolean matched, Instant requested) {
        return completeLogin(id, expected, matched, requested, null);
    }

    @Override public LoginCompletion completeLogin(long id, long expected, boolean matched, Instant requested, String address) {
        if (!validRequest(id, expected, requested)) return result(Outcome.NOT_STARTED);
        return write(c -> {
            StaffAccount account = locked(c, id).orElse(null);
            Instant now = currentTime(requested, account);
            Outcome refusal = refusal(c, account, id, expected, now, "LOGIN", address);
            if (refusal != null) return result(refusal);
            if (!matched) {
                failure(c, account, now);
                auditDenial(c, now, "LOGIN", id, "INVALID_PASSWORD", address);
                return result(Outcome.DENIED);
            }
            clear(c, account, now);
            auditSuccess(c, now, "LOGIN", id, address);
            return new LoginCompletion(Outcome.SUCCESS, new StaffPrincipal(id, account.role(),
                    account.authVersion(), account.mustChangePassword()));
        }, StaffJdbcRepository::result);
    }

    @Override public Outcome recordPasswordMismatch(long id, long expected, Instant requested) {
        return recordPasswordMismatch(id, expected, requested, null);
    }

    @Override public Outcome recordPasswordMismatch(long id, long expected, Instant requested, String address) {
        if (!validRequest(id, expected, requested)) return Outcome.NOT_STARTED;
        return write(c -> {
            StaffAccount account = locked(c, id).orElse(null);
            Instant now = currentTime(requested, account);
            Outcome refusal = refusal(c, account, id, expected, now, "PASSWORD_CHANGE", address);
            if (refusal != null) return refusal;
            failure(c, account, now);
            audit(c, StaffJdbcSql.AUDIT_PASSWORD_MISMATCH, address, 4, ps -> {
                ps.setLong(1, now.toEpochMilli()); ps.setLong(2, id); ps.setString(3, Long.toString(id));
            });
            return Outcome.DENIED;
        }, Function.identity());
    }

    @Override public Outcome changeOwnPassword(long id, long expected, String newHash, Instant requested) {
        return changeOwnPassword(id, expected, newHash, requested, null);
    }

    @Override public Outcome changeOwnPassword(long id, long expected, String newHash, Instant requested, String address) {
        if (!validRequest(id, expected, requested) || !StaffJdbcSql.validHash(newHash)) return Outcome.NOT_STARTED;
        return write(c -> {
            StaffAccount account = locked(c, id).orElse(null);
            Instant now = currentTime(requested, account);
            Outcome refusal = refusal(c, account, id, expected, now, "PASSWORD_CHANGE", address);
            if (refusal != null) return refusal;
            Math.incrementExact(account.authVersion());
            update(c, StaffJdbcSql.PASSWORD, ps -> {
                ps.setString(1, newHash); ps.setLong(2, now.toEpochMilli()); bindWhere(ps, 3, account);
            });
            auditSuccess(c, now, "PASSWORD_CHANGE", id, address);
            return Outcome.SUCCESS;
        }, Function.identity());
    }

    @Override public Outcome recordDeniedAttempt(Reason reason, Long id, Instant requested) {
        return recordDeniedAttempt(reason, id, requested, null);
    }

    @Override public Outcome recordDeniedAttempt(Reason reason, Long id, Instant requested, String address) {
        if (reason == null || !validTime(requested) || (reason == Reason.UNKNOWN_LOGIN ? id != null : id == null || id <= 0))
            return Outcome.NOT_STARTED;
        return write(c -> {
            Instant now = currentTime(requested, null);
            if (reason == Reason.UNKNOWN_LOGIN) {
                audit(c, StaffJdbcSql.AUDIT_UNKNOWN, address, 2, ps -> ps.setLong(1, now.toEpochMilli()));
            } else {
                // Reason describes the observed rejected request; no counters are changed here.
                auditDenial(c, now, "LOGIN", id, reason.name(), address);
            }
            return Outcome.DENIED;
        }, Function.identity());
    }

    @Override public Outcome recordPasswordDeniedAttempt(Reason reason, long id, Instant requested, String address) {
        if (id <= 0 || !validTime(requested) || reason == null || reason == Reason.UNKNOWN_LOGIN)
            return Outcome.NOT_STARTED;
        return write(c -> {
            auditDenial(c, currentTime(requested, null), "PASSWORD_CHANGE", id, reason.name(), address);
            return Outcome.DENIED;
        }, Function.identity());
    }

    @Override public Outcome recordAdmissionAudit(Instant requested, long rateLimit, long busy) {
        if (!validTime(requested) || rateLimit < 0 || busy < 0 || (rateLimit == 0 && busy == 0))
            return Outcome.NOT_STARTED;
        return write(c -> {
            Instant now = currentTime(requested, null);
            if (rateLimit > 0) update(c, StaffJdbcSql.AUDIT_ADMISSION_RATE, ps -> {
                ps.setLong(1, now.toEpochMilli()); ps.setString(2, Long.toString(rateLimit));
            });
            if (busy > 0) update(c, StaffJdbcSql.AUDIT_ADMISSION_BUSY, ps -> {
                ps.setLong(1, now.toEpochMilli()); ps.setString(2, Long.toString(busy));
            });
            return Outcome.SUCCESS;
        }, Function.identity());
    }

    private Outcome refusal(Connection c, StaffAccount account, long id, long expected, Instant now, String operation, String address) {
        if (account == null || account.id() != id || !account.active() || account.authVersion() != expected) {
            auditDenial(c, now, operation, id, "CONFLICT", address);
            return Outcome.CONFLICT;
        }
        if (attempts.isLocked(state(account), now)) {
            auditDenial(c, now, operation, id, "LOCKED", address);
            return Outcome.DENIED;
        }
        return null;
    }

    private void clear(Connection c, StaffAccount account, Instant now) {
        update(c, StaffJdbcSql.CLEAR_FAILURES, ps -> { ps.setLong(1, now.toEpochMilli()); bindWhere(ps, 2, account); });
    }
    private void failure(Connection c, StaffAccount account, Instant now) {
        LoginAttemptState next = attempts.onFailure(state(account), now);
        if (next.lockedUntil() == null) {
            update(c, StaffJdbcSql.FAILURE, ps -> {
                ps.setInt(1, next.failedCount()); ps.setLong(2, now.toEpochMilli()); bindWhere(ps, 3, account);
            });
        } else {
            update(c, StaffJdbcSql.LOCK, ps -> {
                ps.setLong(1, next.lockedUntil().toEpochMilli()); ps.setLong(2, now.toEpochMilli()); bindWhere(ps, 3, account);
            });
        }
    }
    private static LoginAttemptState state(StaffAccount account) {
        Long until = account.lockedUntilEpochMs();
        return new LoginAttemptState(account.failedLoginCount(), until == null ? null : Instant.ofEpochMilli(until));
    }
    private static void bindWhere(PreparedStatement ps, int start, StaffAccount account) throws SQLException {
        Math.incrementExact(account.version());
        ps.setLong(start, account.id()); ps.setLong(start + 1, account.version()); ps.setLong(start + 2, account.authVersion());
    }
    private static void auditSuccess(Connection c, Instant now, String operation, long id, String address) {
        audit(c, StaffJdbcSql.AUDIT_SUCCESS, address, 5, ps -> {
            ps.setLong(1, now.toEpochMilli()); ps.setLong(2, id); ps.setString(3, operation); ps.setString(4, Long.toString(id));
        });
    }
    private static void auditDenial(Connection c, Instant now, String operation, long id, String reason, String address) {
        audit(c, StaffJdbcSql.AUDIT_DENIAL, address, 5, ps -> {
            ps.setLong(1, now.toEpochMilli()); ps.setString(2, operation); ps.setString(3, Long.toString(id)); ps.setString(4, reason);
        });
    }

    private static void audit(Connection c, String sql, String address, int addressIndex, Binder bind) {
        if (!StaffJdbcSql.validAddress(address)) {
            update(c, sql, bind); // SQL literal NULL; never record malformed/unavailable addresses.
        } else {
            update(c, StaffJdbcSql.withAddress(sql), ps -> {
                bind.bind(ps); ps.setString(addressIndex, address);
            });
        }
    }

    private Optional<StaffAccount> locked(Connection c, long id) {
        return find(c, StaffJdbcSql.LOCK_BY_ID, ps -> ps.setLong(1, id));
    }
    private static Optional<StaffAccount> find(Connection c, String sql, Binder bind) {
        try (var ps = c.prepareStatement(sql)) {
            bind.bind(ps);
            try (var rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                StaffAccount account = map(rs);
                if (rs.next()) throw rejected();
                return Optional.of(account);
            }
        } catch (SQLException | RuntimeException failure) { throw rejected(); }
    }
    private static StaffAccount map(ResultSet rs) throws SQLException {
        long id = requiredLong(rs, "id");
        String login = rs.getString("login_id"), name = rs.getString("name"), hash = rs.getString("password_hash");
        StaffRole role = StaffRole.valueOf(rs.getString("role"));
        boolean active = flag(rs, "is_active"), forced = flag(rs, "must_change_password");
        int count = requiredInt(rs, "failed_login_count");
        long rawUntil = rs.getLong("locked_until_epoch_ms");
        Long until = rs.wasNull() ? null : rawUntil;
        return new StaffAccount(id, login, name, hash, role, active, forced, count, until,
                requiredLong(rs, "auth_version"), requiredLong(rs, "version"),
                requiredLong(rs, "created_at_epoch_ms"), requiredLong(rs, "updated_at_epoch_ms"));
    }
    private static long requiredLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column); if (rs.wasNull()) throw rejected(); return value;
    }
    private static int requiredInt(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column); if (rs.wasNull()) throw rejected(); return value;
    }
    private static boolean flag(ResultSet rs, String column) throws SQLException {
        int value = requiredInt(rs, column); if (value != 0 && value != 1) throw rejected(); return value == 1;
    }
    @FunctionalInterface private interface Binder { void bind(PreparedStatement ps) throws SQLException; }
    private static void update(Connection c, String sql, Binder bind) {
        try (var ps = c.prepareStatement(sql)) {
            bind.bind(ps); if (ps.executeUpdate() != 1) throw rejected();
        } catch (SQLException | RuntimeException failure) { throw rejected(); }
    }
    private static boolean validTime(Instant now) {
        try { return now != null && now.toEpochMilli() >= 0; }
        catch (ArithmeticException invalid) { return false; }
    }
    private static boolean validRequest(long id, long expected, Instant now) {
        return id > 0 && expected > 0 && validTime(now);
    }
    private Instant currentTime(Instant requested, StaffAccount account) {
        // Sample after acquiring the row lock, not while the password is being verified.
        Instant now = clock.instant();
        if (!validTime(now) || now.isBefore(requested)
                || (account != null && now.toEpochMilli() < account.updatedAtEpochMs())) throw rejected();
        return now;
    }
    private <T> T read(Function<Connection, T> work) {
        try { return source.inTransaction(TX_TIMEOUT_SECONDS, work); }
        catch (SQLException | RuntimeException failure) { throw rejected(); }
    }
    private <T> T write(Function<Connection, T> work, Function<Outcome, T> error) {
        try { return source.inTransaction(TX_TIMEOUT_SECONDS, work); }
        catch (SQLException | RuntimeException failure) { return error.apply(classify(failure)); }
    }
    static Outcome classify(Throwable failure) {
        if (failure instanceof ValidatingDataSource.TransactionNotStarted) return Outcome.NOT_STARTED;
        ValidatingDataSource.TransactionFailure proof = failure instanceof ValidatingDataSource.TransactionFailure tx ? tx : null;
        for (Throwable suppressed : failure.getSuppressed()) {
            if (suppressed instanceof ValidatingDataSource.TransactionFailure tx) {
                if (proof != null) return Outcome.COMMIT_UNKNOWN;
                proof = tx;
            }
        }
        if (proof == null) return Outcome.COMMIT_UNKNOWN;
        return switch (proof.outcome()) {
            case NOT_STARTED -> Outcome.NOT_STARTED;
            case ROLLED_BACK -> Outcome.ROLLED_BACK;
            case COMMITTED -> Outcome.COMMITTED_UNSAFE;
            default -> Outcome.COMMIT_UNKNOWN;
        };
    }
    private static LoginCompletion result(Outcome outcome) { return new LoginCompletion(outcome, null); }
    private static IllegalStateException rejected() { return new IllegalStateException("STAFF_JDBC_OPERATION_REJECTED"); }
    // IMP-02D candidate: all staff-admin writers acquire the same primary-index range lock.
    // Never connect this implementation to the application until separate DB/GATE approval.
    private final StaffManagementPolicy managementPolicy = new StaffManagementPolicy();

    @Override public Listing list(StaffPrincipal actor, Instant requested) {
        if (!adminPrincipal(actor) || !validTime(requested)) return Listing.failure(Status.DENIED);
        try {
            return read(c -> {
                StaffAccount current = locked(c, actor.staffId()).orElse(null);
                Instant now = currentTime(requested, current);
                if (!currentAdmin(actor,current,now)) return Listing.failure(Status.DENIED);
                List<StaffSummary> result = new ArrayList<>();
                try (var ps = c.prepareStatement(StaffJdbcSql.SUMMARIES); var rs = ps.executeQuery()) {
                    while (rs.next()) result.add(new StaffSummary(requiredLong(rs,"id"),rs.getString("login_id"),rs.getString("name"),StaffRole.valueOf(rs.getString("role")),flag(rs,"is_active"),requiredLong(rs,"version")));
                    return new Listing(Status.SUCCESS,result);
                } catch (SQLException | RuntimeException e) { throw rejected(); }
            });
        } catch (RuntimeException e) { return Listing.failure(Status.INTERNAL_ERROR); }
    }

    @Override public ReactivationPreparation prepareReactivation(StaffPrincipal actor,long id,long version,Instant requested) {
        if (!adminPrincipal(actor)) return new ReactivationPreparation(Status.DENIED,null);
        if (!validRequest(id,version,requested)) return new ReactivationPreparation(Status.INVALID_INPUT,null);
        try {
            return read(c -> {
                // Ascending row lock order; no Argon2 work in this transaction.
                long first=Math.min(actor.staffId(),id), second=Math.max(actor.staffId(),id);
                StaffAccount a=locked(c,first).orElse(null), b=first==second?a:locked(c,second).orElse(null);
                StaffAccount current=actor.staffId()==first?a:b, target=id==first?a:b;
                Instant now=currentTime(requested,current);
                if (!currentAdmin(actor,current,now)) return new ReactivationPreparation(Status.DENIED,null);
                if (target==null) return new ReactivationPreparation(Status.NOT_FOUND,null);
                if (target.version()!=version) return new ReactivationPreparation(Status.CONFLICT,null);
                if (target.active()) return new ReactivationPreparation(Status.NO_CHANGE,null);
                return new ReactivationPreparation(Status.SUCCESS,target.passwordHash());
            });
        } catch(RuntimeException failure) { return new ReactivationPreparation(Status.INTERNAL_ERROR,null); }
    }

    @Override public Status change(StaffPrincipal actor, Command command, Instant requested, String address) {
        if (!adminPrincipal(actor)) return Status.DENIED;
        if (!validTime(requested) || !validCommand(command)) return Status.INVALID_INPUT;
        return write(c -> {
            List<StaffAccount> all = managementLockedRows(c);
            StaffAccount current = byId(all,actor.staffId());
            Instant now = currentTime(requested,current);
            if (!currentAdmin(actor,current,now)) return Status.DENIED;
            if (command.action()==Action.CREATE) {
                if (all.stream().anyMatch(a -> a.loginId().equals(command.loginId())))
                    return managementRefusal(c,actor,command,now,Status.DUPLICATE_LOGIN,null,address);
                long id = insertManaged(c,command.loginId(),command.name(),command.passwordHash(),command.role(),now);
                managementAudit(c,actor,command.action(),now,id,null,address);
                return Status.SUCCESS;
            }
            StaffAccount target = byId(all,command.targetId());
            if (target == null) return managementRefusal(c,actor,command,now,Status.NOT_FOUND,null,address);
            if (now.toEpochMilli()<target.updatedAtEpochMs()) throw rejected();
            if (managementPolicy.checkVersion(command.expectedVersion(),target.version()) != StaffManagementPolicy.Result.ALLOWED)
                return managementRefusal(c,actor,command,now,Status.CONFLICT,target.id(),address);
            long count = all.stream().filter(a->a.active() && a.role()==StaffRole.ADMIN).count();
            if (target.id()==actor.staffId() && (command.action()==Action.DEACTIVATE || command.action()==Action.RESET_PASSWORD || (command.action()==Action.CHANGE_ROLE && command.role()!=StaffRole.ADMIN)))
                return managementRefusal(c,actor,command,now,Status.DENIED,target.id(),address);
            StaffManagementPolicy.Result decision = switch(command.action()) {
                case RENAME -> target.name().equals(command.name()) ? StaffManagementPolicy.Result.NO_CHANGE : StaffManagementPolicy.Result.ALLOWED;
                case CHANGE_ROLE -> managementPolicy.canChangeRole(target,command.role(),count);
                case DEACTIVATE -> managementPolicy.canDeactivate(target,count);
                case REACTIVATE -> managementPolicy.canReactivate(target);
                case RESET_PASSWORD -> StaffManagementPolicy.Result.ALLOWED;
                default -> throw rejected();
            };
            if (decision==StaffManagementPolicy.Result.NO_CHANGE) return Status.NO_CHANGE;
            if (decision==StaffManagementPolicy.Result.LAST_ADMIN_PROTECTED)
                return managementRefusal(c,actor,command,now,Status.LAST_ADMIN_PROTECTED,target.id(),address);
            if (decision!=StaffManagementPolicy.Result.ALLOWED) throw rejected();
            if (command.action()==Action.REACTIVATE && target.passwordHash().equals(command.passwordHash()))
                return managementRefusal(c,actor,command,now,Status.DENIED,target.id(),address);
            if (command.action()!=Action.RENAME) Math.incrementExact(target.authVersion());
            switch(command.action()) {
                case RENAME -> update(c,StaffManagementSql.RENAME,ps->{ps.setString(1,command.name()); ps.setLong(2,now.toEpochMilli()); bindWhere(ps,3,target);});
                case CHANGE_ROLE -> update(c,StaffManagementSql.ROLE,ps->{ps.setString(1,command.role().name()); ps.setLong(2,now.toEpochMilli()); bindWhere(ps,3,target);});
                case DEACTIVATE -> update(c,StaffManagementSql.DEACTIVATE,ps->{ps.setLong(1,now.toEpochMilli()); bindWhere(ps,2,target);});
                case REACTIVATE, RESET_PASSWORD -> update(c,command.action()==Action.REACTIVATE?StaffManagementSql.REACTIVATE:StaffManagementSql.RESET_PASSWORD,ps->{ps.setString(1,command.passwordHash()); ps.setLong(2,now.toEpochMilli()); bindWhere(ps,3,target);});
                default -> throw rejected();
            }
            managementAudit(c,actor,command.action(),now,target.id(),null,address);
            return Status.SUCCESS;
        },StaffJdbcRepository::managementOutcome);
    }

    // Internal primitive only. No Controller, CLI, bean, public host route or recovery bypass.
    // Host approval, identity/secret handling, and real empty-range concurrency IT are separate gates.
    Status initializeFirstAdministrator(String login,String name,String hash,Instant requested) {
        if (!validTime(requested) || !StaffManagementSql.validLogin(login) || !StaffManagementSql.validName(name) || !StaffJdbcSql.validHash(hash)) return Status.INVALID_INPUT;
        return write(c -> {
            if (!managementLockedRows(c).isEmpty()) return Status.DENIED;
            Instant now=currentTime(requested,null);
            long id=insertManaged(c,login,name,hash,StaffRole.ADMIN,now);
            update(c,StaffManagementSql.BOOTSTRAP_AUDIT,ps->{ps.setLong(1,now.toEpochMilli()); ps.setString(2,Long.toString(id));});
            return Status.SUCCESS;
        },StaffJdbcRepository::managementOutcome);
    }
    private static boolean adminPrincipal(StaffPrincipal actor) {
        return actor!=null && actor.staffId()>0 && actor.authVersion()>0 && actor.role()==StaffRole.ADMIN && !actor.mustChangePassword();
    }
    private boolean currentAdmin(StaffPrincipal actor,StaffAccount current,Instant now) {
        return current!=null && current.id()==actor.staffId() && current.active() && current.role()==StaffRole.ADMIN && !current.mustChangePassword() && current.authVersion()==actor.authVersion() && !attempts.isLocked(state(current),now);
    }
    private static StaffAccount byId(List<StaffAccount> rows,long id) {
        return rows.stream().filter(a->a.id()==id).findFirst().orElse(null);
    }
    private static List<StaffAccount> managementLockedRows(Connection c) {
        List<StaffAccount> result=new ArrayList<>();
        long previous=0;
        try(var ps=c.prepareStatement(StaffManagementSql.LOCK_ALL); var rs=ps.executeQuery()) {
            while(rs.next()) {
                StaffAccount account=map(rs);
                if (account.id()<=previous) throw rejected();
                previous=account.id(); result.add(account);
            }
            return result;
        } catch(SQLException | RuntimeException failure) { throw rejected(); }
    }
    private static boolean validCommand(Command cmd) {
        if(cmd==null || cmd.action()==null) return false;
        if(cmd.action()==Action.CREATE) return cmd.targetId()==0 && cmd.expectedVersion()==0 && StaffManagementSql.validLogin(cmd.loginId()) && StaffManagementSql.validName(cmd.name()) && cmd.role()!=null && StaffJdbcSql.validHash(cmd.passwordHash());
        if(cmd.targetId()<=0 || cmd.expectedVersion()<=0 || cmd.loginId()!=null) return false;
        return switch(cmd.action()) {
            case RENAME -> StaffManagementSql.validName(cmd.name()) && cmd.role()==null && cmd.passwordHash()==null;
            case CHANGE_ROLE -> cmd.name()==null && cmd.role()!=null && cmd.passwordHash()==null;
            case DEACTIVATE -> cmd.name()==null && cmd.role()==null && cmd.passwordHash()==null;
            case REACTIVATE,RESET_PASSWORD -> cmd.name()==null && cmd.role()==null && StaffJdbcSql.validHash(cmd.passwordHash());
            default -> false;
        };
    }
    private static long insertManaged(Connection c,String login,String name,String hash,StaffRole role,Instant now) {
        update(c,StaffManagementSql.INSERT,ps->{ps.setString(1,login); ps.setString(2,name); ps.setString(3,hash); ps.setString(4,role.name()); ps.setLong(5,now.toEpochMilli()); ps.setLong(6,now.toEpochMilli());});
        StaffAccount inserted=find(c,StaffManagementSql.LOCK_LOGIN,ps->ps.setString(1,login)).orElseThrow(StaffJdbcRepository::rejected);
        if (!inserted.loginId().equals(login) || !inserted.name().equals(name) || !inserted.passwordHash().equals(hash) || inserted.role()!=role || !inserted.active() || !inserted.mustChangePassword() || inserted.failedLoginCount()!=0 || inserted.lockedUntilEpochMs()!=null || inserted.version()!=1 || inserted.authVersion()!=1 || inserted.createdAtEpochMs()!=now.toEpochMilli() || inserted.updatedAtEpochMs()!=now.toEpochMilli()) throw rejected();
        return inserted.id();
    }
    private static Status managementRefusal(Connection c,StaffPrincipal actor,Command cmd,Instant now,Status status,Long id,String address) {
        managementAudit(c,actor,cmd.action(),now,id,status,address);
        return status;
    }
    private static void managementAudit(Connection c,StaffPrincipal actor,Action action,Instant now,Long id,Status reason,String address) {
        String sql=reason==null?StaffManagementSql.SUCCESS:id==null?StaffManagementSql.FAILURE_NO_TARGET:StaffManagementSql.FAILURE;
        boolean hasAddress=StaffJdbcSql.validAddress(address);
        update(c,hasAddress?StaffManagementSql.withAddress(sql):sql,ps->{
            int n=1; ps.setLong(n++,now.toEpochMilli()); ps.setLong(n++,actor.staffId()); ps.setString(n++,StaffManagementSql.operation(action));
            if(id!=null) ps.setString(n++,Long.toString(id));
            if(reason!=null) ps.setString(n++,reason.name());
            if(hasAddress) ps.setString(n,address);
        });
    }
    private static Status managementOutcome(Outcome outcome) {
        return switch(outcome) {
            case SUCCESS -> Status.SUCCESS; case DENIED -> Status.DENIED; case CONFLICT -> Status.CONFLICT;
            case NOT_STARTED -> Status.NOT_STARTED; case ROLLED_BACK -> Status.ROLLED_BACK;
            case COMMIT_UNKNOWN -> Status.COMMIT_UNKNOWN; case COMMITTED_UNSAFE -> Status.COMMITTED_UNSAFE;
        };
    }
}
