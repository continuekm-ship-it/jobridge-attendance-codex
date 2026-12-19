package jp.jobridge.attendance.config;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import jp.jobridge.attendance.dto.QrPunchResult;
import jp.jobridge.attendance.model.Attendance;
import jp.jobridge.attendance.model.AttendanceType;
import jp.jobridge.attendance.model.BaseSchedule;
import jp.jobridge.attendance.model.DailySchedule;
import jp.jobridge.attendance.model.RegistrationMethod;
import jp.jobridge.attendance.model.ResolvedSchedule;
import jp.jobridge.attendance.model.ScheduleSource;
import jp.jobridge.attendance.model.User;
import jp.jobridge.attendance.model.UserStatus;
import jp.jobridge.attendance.service.QrPunchService;
import jp.jobridge.attendance.service.ScheduleResolver;

/** QR-IMPL02 stage 2: business reads/writes of one QR punch inside an already open transaction.
 * Unwired. The caller (QrGuardJdbcRepository.Tx) owns lock order, time pinning and the guard transition. */
final class QrPunchJdbc {
    @FunctionalInterface private interface Binder { void bind(PreparedStatement ps) throws SQLException; }
    @FunctionalInterface private interface Mapper<T> { T map(ResultSet rs) throws SQLException; }
    private final Connection c;

    QrPunchJdbc(Connection c) { this.c = c; }

    private static IllegalStateException rejected() { return new IllegalStateException("QR_PUNCH_JDBC_OPERATION_REJECTED"); }

    private <T> List<T> query(String sql, Binder bind, Mapper<T> mapper) {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bind.bind(ps);
            try (ResultSet rs = ps.executeQuery()) {
                var rows = new ArrayList<T>();
                while (rs.next()) rows.add(mapper.map(rs));
                return rows;
            }
        } catch (SQLException | RuntimeException failure) { throw rejected(); }
    }
    private void update(String sql, Object... values) {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) {
                if (values[i] instanceof Long l) ps.setLong(i + 1, l);
                else if (values[i] instanceof String s) ps.setString(i + 1, s);
                else throw rejected();
            }
            if (ps.executeUpdate() != 1) throw rejected();
        } catch (SQLException | RuntimeException failure) { throw rejected(); }
    }

    private static long requiredLong(ResultSet rs, String column) throws SQLException {
        long v = rs.getLong(column); if (rs.wasNull()) throw rejected(); return v;
    }
    private static Long optionalLong(ResultSet rs, String column) throws SQLException {
        long v = rs.getLong(column); return rs.wasNull() ? null : v;
    }
    private static LocalTime optionalTime(ResultSet rs, String column) throws SQLException {
        String v = rs.getString(column); return v == null ? null : LocalTime.parse(v);
    }

    /** The request id must not exist yet (locked, so a concurrent identical request waits and then rejects). */
    void requireNoRequest(String requestId) {
        if (!query(QrPunchSql.REQUEST_LOCK, ps -> ps.setString(1, requestId), rs -> rs.getString(1)).isEmpty()) throw rejected();
    }

    /** Unlocked lookup only to learn which user to lock first. Result is re-verified under locks. */
    record CredentialRef(long id, long userId) {}
    CredentialRef credentialRef(String tokenHash) {
        var rows = query(QrPunchSql.CREDENTIAL_BY_HASH, ps -> ps.setString(1, tokenHash),
                rs -> new CredentialRef(requiredLong(rs, "id"), requiredLong(rs, "user_id")));
        if (rows.size() > 1) throw rejected();
        return rows.isEmpty() ? null : rows.get(0); // null = unknown QR (stored as INVALID_QR)
    }

    User lockUser(long userId) {
        var rows = query(QrPunchSql.USER_LOCK, ps -> ps.setLong(1, userId), rs -> {
            String kana = rs.getString("name_kana");
            String end = rs.getString("enrollment_end_date");
            return new User(requiredLong(rs, "id"), rs.getString("name"), kana, LocalDate.parse(rs.getString("enrollment_start_date")),
                    end == null ? null : LocalDate.parse(end), UserStatus.valueOf(rs.getString("status")),
                    requiredLong(rs, "version"), requiredLong(rs, "created_at_epoch_ms"), requiredLong(rs, "updated_at_epoch_ms"));
        });
        if (rows.size() != 1 || rows.get(0).id() != userId) throw rejected();
        return rows.get(0);
    }

    /** Re-verify under lock: same user, same hash and still active. */
    boolean lockCredential(CredentialRef ref, String tokenHash) {
        var rows = query(QrPunchSql.CREDENTIAL_LOCK, ps -> ps.setLong(1, ref.id()), rs -> {
            Long revoked = optionalLong(rs, "revoked_at_epoch_ms");
            return requiredLong(rs, "user_id") == ref.userId() && tokenHash.equals(rs.getString("token_hash")) && revoked == null;
        });
        if (rows.size() != 1) throw rejected();
        return rows.get(0); // false = revoked or changed since the unlocked lookup (stored as INVALID_QR)
    }

    /** null = no successful scan yet (a definite fact under the lock). */
    Long lockScan(long userId) {
        var rows = query(QrPunchSql.SCAN_LOCK, ps -> ps.setLong(1, userId), rs -> requiredLong(rs, "last_success_at_epoch_ms"));
        if (rows.size() > 1) throw rejected();
        return rows.isEmpty() ? null : rows.get(0);
    }

    List<Attendance> attendance(long userId, LocalDate date) {
        return List.copyOf(query(QrPunchSql.ATTENDANCE_LOCK, ps -> { ps.setLong(1, userId); ps.setString(2, date.toString()); }, rs -> {
            int deleted = rs.getInt("is_deleted");
            if (rs.wasNull() || (deleted != 0 && deleted != 1)) throw rejected();
            String start = rs.getString("start_method"), end = rs.getString("end_method");
            return new Attendance(requiredLong(rs, "id"), requiredLong(rs, "user_id"), LocalDate.parse(rs.getString("attendance_date")),
                    AttendanceType.valueOf(rs.getString("attendance_type")), optionalTime(rs, "scheduled_start_time"),
                    optionalTime(rs, "scheduled_end_time"), Attendance.Source.valueOf(rs.getString("schedule_source")),
                    optionalLong(rs, "actual_start_at_epoch_s"), optionalLong(rs, "actual_end_at_epoch_s"), rs.getString("contact_status"),
                    start == null ? null : RegistrationMethod.valueOf(start), end == null ? null : RegistrationMethod.valueOf(end),
                    rs.getString("note"), optionalLong(rs, "created_by_staff_id"), optionalLong(rs, "updated_by_staff_id"),
                    optionalLong(rs, "terminal_id"), deleted == 1, optionalLong(rs, "deleted_at_epoch_ms"),
                    optionalLong(rs, "deleted_by_staff_id"), requiredLong(rs, "version"), requiredLong(rs, "created_at_epoch_ms"),
                    requiredLong(rs, "updated_at_epoch_ms"));
        }));
    }

    /** Resolved with the existing ScheduleResolver (daily over base, UNSET when neither). */
    QrPunchService.Schedule schedule(long userId, LocalDate date) {
        List<BaseSchedule> base = query(QrPunchSql.BASE_READ, ps -> { ps.setLong(1, userId); ps.setString(2, date.toString()); },
                rs -> new BaseSchedule(requiredLong(rs, "id"), requiredLong(rs, "user_id"), LocalDate.parse(rs.getString("effective_from_date")),
                        optionalTime(rs, "start_time"), optionalTime(rs, "end_time"), requiredLong(rs, "updated_by_staff_id"),
                        requiredLong(rs, "version"), requiredLong(rs, "created_at_epoch_ms"), requiredLong(rs, "updated_at_epoch_ms")));
        List<DailySchedule> daily = query(QrPunchSql.DAILY_READ, ps -> { ps.setLong(1, userId); ps.setString(2, date.toString()); },
                rs -> new DailySchedule(requiredLong(rs, "id"), requiredLong(rs, "user_id"), LocalDate.parse(rs.getString("schedule_date")),
                        optionalTime(rs, "start_time"), optionalTime(rs, "end_time"), requiredLong(rs, "updated_by_staff_id"),
                        requiredLong(rs, "version"), requiredLong(rs, "created_at_epoch_ms"), requiredLong(rs, "updated_at_epoch_ms")));
        ResolvedSchedule r = new ScheduleResolver().resolve(userId, date, base, daily);
        Attendance.Source source = switch (r.source()) {
            case BASE -> Attendance.Source.BASE;
            case DAILY -> Attendance.Source.DAILY;
            case UNSET -> Attendance.Source.UNSET;
        };
        return new QrPunchService.Schedule(userId, date, r.startTime(), r.endTime(), source);
    }

    /** CHECK_IN: INSERT only (never upsert). Returns after the row is re-read under lock. */
    void insertAttendance(QrPunchService.Plan plan, QrPunchService.Schedule schedule, long now) {
        var values = new ArrayList<Object>();
        values.add(plan.userId()); values.add(schedule.date().toString());
        if (schedule.start() != null) values.add(schedule.start().toString() + ":00");
        if (schedule.end() != null) values.add(schedule.end().toString() + ":00");
        values.add(schedule.source().name()); values.add(now / 1000); values.add(plan.terminalId()); values.add(now); values.add(now);
        update(QrPunchSql.attendanceInsert(schedule.start() != null, schedule.end() != null), values.toArray());
    }

    void checkOut(QrPunchService.Plan plan, Attendance saved) {
        Attendance before = plan.before();
        if (before == null || saved.id() != before.id()) throw rejected();
        update(QrPunchSql.ATTENDANCE_CHECKOUT, saved.actualEndAtEpochS(), plan.terminalId(), plan.operationEpochMs(),
                before.id(), before.userId(), before.version(), before.updatedAtEpochMs());
    }

    void saveScan(long userId, Long expectedLast, long now) {
        if (expectedLast == null) update(QrPunchSql.SCAN_INSERT, userId, now);
        else update(QrPunchSql.SCAN_UPDATE, now, userId, expectedLast);
    }

    void insertRequest(String requestId, long terminalId, String fingerprint, QrPunchResult result, long now) {
        if (result.code() == QrPunchResult.Code.SUCCESS) {
            update(QrPunchSql.REQUEST_INSERT_SUCCESS, requestId, terminalId, fingerprint, result.userId(), result.attendanceId(),
                    result.type().name(), result.actualAtEpochS(), now, result.displayName());
        } else {
            if (result.code() == QrPunchResult.Code.INVALID_QR) {
                if (result.userId() != null) throw rejected();
                update(QrPunchSql.REQUEST_INSERT_INVALID, requestId, terminalId, fingerprint, now);
                return;
            }
            if (result.userId() == null) throw rejected();
            update(QrPunchSql.REQUEST_INSERT_REJECT, requestId, terminalId, fingerprint, result.userId(), result.code().name(), now);
        }
    }

    record RequestRow(long terminalId, String fingerprint, QrPunchResult result) {}
    RequestRow readRequest(String requestId) {
        var rows = query(QrPunchSql.REQUEST_READ, ps -> ps.setString(1, requestId), rs -> {
            QrPunchResult.Code code = QrPunchResult.Code.valueOf(rs.getString("result_code"));
            Long user = optionalLong(rs, "user_id");
            QrPunchResult result;
            if (code == QrPunchResult.Code.SUCCESS) {
                result = new QrPunchResult(code, QrPunchResult.Type.valueOf(rs.getString("result_type")), user,
                        optionalLong(rs, "attendance_id"), optionalLong(rs, "actual_at_epoch_s"), rs.getString("display_name"));
            } else result = QrPunchResult.reject(code, user);
            return new RequestRow(requiredLong(rs, "terminal_id"), rs.getString("request_fingerprint"), result);
        });
        if (rows.size() > 1) throw rejected();
        return rows.isEmpty() ? null : rows.get(0);
    }
}
