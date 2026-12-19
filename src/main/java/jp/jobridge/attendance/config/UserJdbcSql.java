package jp.jobridge.attendance.config;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** QR-IMPL10 (slice 2a) candidate catalog for user search/detail/registration/edit.
 * Not registered with APPLICATION or Spring. Fourth catalog beside QrJdbcSql, QrPunchSql and QrAdminSql.
 * Nullable columns use separate statement variants, so no NULL is ever bound. */
final class UserJdbcSql {
    private UserJdbcSql() {}
    static final String COLUMNS = "id, name, name_kana, enrollment_start_date, enrollment_end_date, status, version, created_at_epoch_ms, updated_at_epoch_ms";
    static final String HISTORY_COLUMNS = "id, user_id, effective_from_date, status, enrollment_start_date, enrollment_end_date, recorded_by_staff_id, recorded_at_epoch_ms";

    // Staff re-authorization. The plain read is for the read-only operations (same RR snapshot as the user rows).
    static final String STAFF_READ = "SELECT id, role, is_active, must_change_password, auth_version FROM staff WHERE id = ?";
    static final String STAFF_LOCK = STAFF_READ + " FOR UPDATE";

    private static String where(boolean like, boolean status) {
        var w = new StringBuilder();
        if (like) w.append(" WHERE (name LIKE ? ESCAPE '!' OR name_kana LIKE ? ESCAPE '!')");
        if (status) w.append(like ? " AND status = ?" : " WHERE status = ?");
        return w.toString();
    }
    static String count(boolean like, boolean status) { return "SELECT COUNT(*) FROM users" + where(like, status); }
    static String page(boolean like, boolean status) { return "SELECT " + COLUMNS + " FROM users" + where(like, status) + " ORDER BY id LIMIT 20 OFFSET ?"; }

    static final String USER_READ = "SELECT " + COLUMNS + " FROM users WHERE id = ?";
    static final String USER_LOCK = USER_READ + " FOR UPDATE";
    static final String HISTORY_ALL = "SELECT " + HISTORY_COLUMNS + " FROM user_status_history WHERE user_id = ? ORDER BY effective_from_date, recorded_at_epoch_ms, id";
    static final String HISTORY_LATEST = "SELECT " + HISTORY_COLUMNS + " FROM user_status_history WHERE user_id = ? ORDER BY effective_from_date DESC, recorded_at_epoch_ms DESC, id DESC LIMIT 1";
    static final String HISTORY_LATEST_LOCK = HISTORY_LATEST.replace(" LIMIT 1", " LIMIT 1 FOR UPDATE");
    static final String QR_ACTIVE = "SELECT id, issued_at_epoch_ms FROM qr_credentials WHERE user_id = ? AND revoked_at_epoch_ms IS NULL";
    static final String QR_ACTIVE_LOCK = QR_ACTIVE + " FOR UPDATE";
    static final String SAME_NAME = "SELECT COUNT(*) FROM users WHERE name = ?";
    static final String SAME_NAME_OTHER = "SELECT COUNT(*) FROM users WHERE name = ? AND id <> ?";
    static final String LAST_ID = "SELECT LAST_INSERT_ID()";

    static String insert(boolean kana, boolean end) {
        return "INSERT INTO users (name, " + (kana ? "name_kana, " : "") + "enrollment_start_date, " + (end ? "enrollment_end_date, " : "")
                + "status, version, created_at_epoch_ms, updated_at_epoch_ms) VALUES (?, " + (kana ? "?, " : "") + "?, " + (end ? "?, " : "") + "?, 1, ?, ?)";
    }
    static String update(boolean kana, boolean end) {
        return "UPDATE users SET name = ?, name_kana = " + (kana ? "?" : "NULL") + ", enrollment_start_date = ?, enrollment_end_date = " + (end ? "?" : "NULL")
                + ", status = ?, version = ?, updated_at_epoch_ms = ? WHERE id = ? AND version = ?";
    }
    static String history(boolean end) {
        return "INSERT INTO user_status_history (user_id, effective_from_date, status, enrollment_start_date, "
                + (end ? "enrollment_end_date, " : "") + "recorded_by_staff_id, recorded_at_epoch_ms) VALUES (?, ?, ?, ?, " + (end ? "?, " : "") + "?, ?)";
    }
    static final String QR_REVOKE = "UPDATE qr_credentials SET revoked_at_epoch_ms = ?, revoked_by_staff_id = ? WHERE id = ? AND user_id = ? AND revoked_at_epoch_ms IS NULL";

    private static final String AUDIT = "INSERT INTO operation_logs (operated_at_epoch_ms, actor_type, actor_id, operation_type, target_type, target_id, result, reason_code, source_address, details) VALUES ";
    static final String AUDIT_SUCCESS = AUDIT + "(?, 'STAFF', ?, ?, 'USER', ?, 'SUCCESS', NULL, NULL, NULL)";
    static final String AUDIT_SUCCESS_ADDRESS = AUDIT + "(?, 'STAFF', ?, ?, 'USER', ?, 'SUCCESS', NULL, ?, NULL)";
    static final Set<String> OPERATIONS = Set.of("USER_CREATE", "USER_UPDATE", "USER_UNCHANGED", "USER_QR_REVOKE_ON_STATUS");

    private static ApprovedJdbcOperations.Parameter lng(Predicate<Long> p) { return new ApprovedJdbcOperations.Parameter("setLong", Long.class, v -> p.test((Long) v)); }
    private static ApprovedJdbcOperations.Parameter txt(Predicate<String> p) { return new ApprovedJdbcOperations.Parameter("setString", String.class, v -> p.test((String) v)); }
    static boolean validText(String s, int max) { return s != null && !s.isBlank() && s.codePointCount(0, s.length()) <= max && s.codePoints().noneMatch(cp -> cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE); }
    private static final ApprovedJdbcOperations.Parameter POS = lng(v -> v > 0), TIME = lng(v -> v >= 0), COUNT = lng(v -> v >= 0 && v < Long.MAX_VALUE / 20 * 20),
            NAME = txt(s -> validText(s, 100)), LIKE = txt(s -> s != null && !s.isEmpty() && s.length() <= 410),
            DATE = txt(s -> s != null && s.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")),
            STATUS = txt(Set.of("ACTIVE", "SUSPENDED", "GRADUATED", "ENDED")::contains),
            OP = txt(OPERATIONS::contains), TARGET = txt(s -> s != null && s.matches("[1-9][0-9]{0,18}")),
            ADDRESS = txt(StaffJdbcSql::validAddress);

    static Map<String, List<ApprovedJdbcOperations.Parameter>> templates() {
        var m = new HashMap<String, List<ApprovedJdbcOperations.Parameter>>();
        m.put(STAFF_READ, List.of(POS)); m.put(STAFF_LOCK, List.of(POS));
        for (boolean like : new boolean[]{false, true}) for (boolean status : new boolean[]{false, true}) {
            var c = new java.util.ArrayList<ApprovedJdbcOperations.Parameter>();
            if (like) { c.add(LIKE); c.add(LIKE); }
            if (status) c.add(STATUS);
            m.put(count(like, status), List.copyOf(c));
            var p = new java.util.ArrayList<>(c); p.add(COUNT);
            m.put(page(like, status), List.copyOf(p));
        }
        m.put(USER_READ, List.of(POS)); m.put(USER_LOCK, List.of(POS));
        m.put(HISTORY_ALL, List.of(POS)); m.put(HISTORY_LATEST, List.of(POS)); m.put(HISTORY_LATEST_LOCK, List.of(POS));
        m.put(QR_ACTIVE, List.of(POS)); m.put(QR_ACTIVE_LOCK, List.of(POS));
        m.put(SAME_NAME, List.of(NAME)); m.put(SAME_NAME_OTHER, List.of(NAME, POS));
        m.put(LAST_ID, List.of());
        for (boolean kana : new boolean[]{false, true}) for (boolean end : new boolean[]{false, true}) {
            var ins = new java.util.ArrayList<ApprovedJdbcOperations.Parameter>();
            ins.add(NAME); if (kana) ins.add(NAME); ins.add(DATE); if (end) ins.add(DATE); ins.add(STATUS); ins.add(TIME); ins.add(TIME);
            m.put(insert(kana, end), List.copyOf(ins));
            var upd = new java.util.ArrayList<ApprovedJdbcOperations.Parameter>();
            upd.add(NAME); if (kana) upd.add(NAME); upd.add(DATE); if (end) upd.add(DATE); upd.add(STATUS); upd.add(POS); upd.add(TIME); upd.add(POS); upd.add(POS);
            m.put(update(kana, end), List.copyOf(upd));
        }
        for (boolean end : new boolean[]{false, true}) {
            var h = new java.util.ArrayList<ApprovedJdbcOperations.Parameter>();
            h.add(POS); h.add(DATE); h.add(STATUS); h.add(DATE); if (end) h.add(DATE); h.add(POS); h.add(TIME);
            m.put(history(end), List.copyOf(h));
        }
        m.put(QR_REVOKE, List.of(TIME, POS, POS, POS));
        m.put(AUDIT_SUCCESS, List.of(TIME, POS, OP, TARGET));
        m.put(AUDIT_SUCCESS_ADDRESS, List.of(TIME, POS, OP, TARGET, ADDRESS));
        return Map.copyOf(m);
    }
    static ApprovedJdbcOperations catalog() { return new ApprovedJdbcOperations(templates()); }
}
