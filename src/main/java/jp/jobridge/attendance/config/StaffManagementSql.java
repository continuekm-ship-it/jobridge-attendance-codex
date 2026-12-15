package jp.jobridge.attendance.config;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import jp.jobridge.attendance.service.StaffInputPolicy;
import jp.jobridge.attendance.repository.StaffManagementRepository.Action;

/** Staff SQL candidates and allowlists for the dedicated IMP-02C/D pools. */
final class StaffManagementSql {
    private StaffManagementSql() {}
    // Candidate: full primary-index locking scan under validated InnoDB RR, including empty range.
    // All administrative writers must use this order; actual gap-lock behavior requires real IT.
    static final String LOCK_ALL="SELECT "+StaffJdbcSql.ACCOUNT_COLUMNS+" FROM staff FORCE INDEX (PRIMARY) ORDER BY id FOR UPDATE";
    static final String LOCK_LOGIN=StaffJdbcSql.BY_LOGIN+" FOR UPDATE";
    static final String INSERT="INSERT INTO staff (login_id, name, password_hash, role, is_active, must_change_password, failed_login_count, locked_until_epoch_ms, auth_version, version, created_at_epoch_ms, updated_at_epoch_ms) VALUES (?, ?, ?, ?, 1, 1, 0, NULL, 1, 1, ?, ?)";
    private static final String WHERE=" WHERE id = ? AND version = ? AND auth_version = ?";
    private static final String VERSION="version = version + 1, updated_at_epoch_ms = ?";
    private static final String AUTH="auth_version = auth_version + 1, "+VERSION;
    private static final String RESET="password_hash = ?, must_change_password = 1, failed_login_count = 0, locked_until_epoch_ms = NULL, ";
    static final String RENAME="UPDATE staff SET name = ?, "+VERSION+WHERE;
    static final String ROLE="UPDATE staff SET role = ?, "+AUTH+WHERE;
    static final String DEACTIVATE="UPDATE staff SET is_active = 0, "+AUTH+WHERE+" AND is_active = 1";
    static final String REACTIVATE="UPDATE staff SET is_active = 1, "+RESET+AUTH+WHERE+" AND is_active = 0";
    static final String RESET_PASSWORD="UPDATE staff SET "+RESET+AUTH+WHERE;
    private static final String AUDIT="INSERT INTO operation_logs (operated_at_epoch_ms, actor_type, actor_id, operation_type, target_type, target_id, result, reason_code, source_address, details) VALUES ";
    static final String SUCCESS=AUDIT+"(?, 'STAFF', ?, ?, 'STAFF', ?, 'SUCCESS', NULL, NULL, NULL)";
    static final String FAILURE=AUDIT+"(?, 'STAFF', ?, ?, 'STAFF', ?, 'FAILURE', ?, NULL, NULL)";
    static final String FAILURE_NO_TARGET=AUDIT+"(?, 'STAFF', ?, ?, NULL, NULL, 'FAILURE', ?, NULL, NULL)";
    static final String BOOTSTRAP_AUDIT=AUDIT+"(?, 'SYSTEM', NULL, 'STAFF_INITIAL_ADMIN', 'STAFF', ?, 'SUCCESS', NULL, NULL, NULL)";
    private static final Set<String> OPERATIONS=Set.of("STAFF_CREATE","STAFF_RENAME","STAFF_CHANGE_ROLE","STAFF_DEACTIVATE","STAFF_REACTIVATE","STAFF_RESET_PASSWORD");
    private static final Set<String> REASONS=Set.of("DENIED","CONFLICT","DUPLICATE_LOGIN","LAST_ADMIN_PROTECTED","NOT_FOUND");
    static String operation(Action action) { return "STAFF_"+action.name(); }
    static boolean validName(String s) { return s!=null && new StaffInputPolicy().validateName(s)==StaffInputPolicy.Result.VALID && s.codePoints().noneMatch(cp -> cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE); }
    static boolean validLogin(String s) { return s!=null && s.matches("[a-z0-9._-]{1,64}"); }
    private static ApprovedJdbcOperations.Parameter lng(Predicate<Long> p) { return new ApprovedJdbcOperations.Parameter("setLong",Long.class,v->p.test((Long)v)); }
    private static ApprovedJdbcOperations.Parameter txt(Predicate<String> p) { return new ApprovedJdbcOperations.Parameter("setString",String.class,v->p.test((String)v)); }
    private static final ApprovedJdbcOperations.Parameter POS=lng(v->v>0), TIME=lng(v->v>=0), LOGIN=txt(StaffManagementSql::validLogin), NAME=txt(StaffManagementSql::validName), HASH=txt(StaffJdbcSql::validHash), ROLE_VALUE=txt(Set.of("ADMIN","STAFF")::contains), OP=txt(OPERATIONS::contains), REASON=txt(REASONS::contains), ADDRESS=txt(StaffJdbcSql::validAddress), TARGET=txt(s->{try{return Long.parseLong(s)>0 && Long.toString(Long.parseLong(s)).equals(s);}catch(NumberFormatException e){return false;}});
    static String withAddress(String sql) {
        if (!Set.of(SUCCESS,FAILURE,FAILURE_NO_TARGET).contains(sql)) throw new IllegalArgumentException("STAFF_AUDIT_SQL_REJECTED");
        return sql.substring(0,sql.length()-"NULL, NULL)".length())+"?, NULL)";
    }
    static Map<String,List<ApprovedJdbcOperations.Parameter>> templates() {
        Map<String,List<ApprovedJdbcOperations.Parameter>> map=new HashMap<>();
        map.put(LOCK_ALL,List.of()); map.put(LOCK_LOGIN,List.of(LOGIN));
        map.put(INSERT,List.of(LOGIN,NAME,HASH,ROLE_VALUE,TIME,TIME));
        map.put(RENAME,List.of(NAME,TIME,POS,POS,POS)); map.put(ROLE,List.of(ROLE_VALUE,TIME,POS,POS,POS));
        map.put(DEACTIVATE,List.of(TIME,POS,POS,POS)); map.put(REACTIVATE,List.of(HASH,TIME,POS,POS,POS)); map.put(RESET_PASSWORD,List.of(HASH,TIME,POS,POS,POS));
        map.put(SUCCESS,List.of(TIME,POS,OP,TARGET)); map.put(FAILURE,List.of(TIME,POS,OP,TARGET,REASON)); map.put(FAILURE_NO_TARGET,List.of(TIME,POS,OP,REASON));
        map.put(BOOTSTRAP_AUDIT,List.of(TIME,TARGET));
        for(String sql:List.of(SUCCESS,FAILURE,FAILURE_NO_TARGET)) {
            var params=new java.util.ArrayList<ApprovedJdbcOperations.Parameter>(map.get(sql)); params.add(ADDRESS); map.put(withAddress(sql),List.copyOf(params));
        }
        return Map.copyOf(map);
    }
    // Only the two identical success-audit shapes may share a combined rule.
    // Keep the separate C/D catalogs unchanged. Do not register APPLICATION.
    static Map<String,List<ApprovedJdbcOperations.Parameter>> combinedTemplates() {
        Map<String,List<ApprovedJdbcOperations.Parameter>> map=new HashMap<>(StaffJdbcSql.templates());
        var management=templates();
        var overlap=new java.util.HashSet<>(map.keySet());
        overlap.retainAll(management.keySet());
        if (!overlap.equals(Set.of(SUCCESS,withAddress(SUCCESS))))
            throw new IllegalStateException("DUPLICATE_STAFF_SQL");
        management.forEach((sql,params)->{
            if (!overlap.contains(sql)) { map.put(sql,params); return; }
            var existing=map.get(sql);
            if (existing.size()!=params.size() || existing.size()!=(sql.equals(SUCCESS)?4:5))
                throw new IllegalStateException("DUPLICATE_STAFF_SQL");
            var merged=new java.util.ArrayList<ApprovedJdbcOperations.Parameter>();
            for (int i=0;i<existing.size();i++) {
                var a=existing.get(i); var b=params.get(i);
                if (!a.setter().equals(b.setter()) || a.type()!=b.type())
                    throw new IllegalStateException("DUPLICATE_STAFF_SQL");
                // Only operation_type (third binding) is a union; other bindings
                // must satisfy both original rules, including numeric source IP.
                Predicate<Object> rule=i==2?a.condition().or(b.condition()):a.condition().and(b.condition());
                merged.add(new ApprovedJdbcOperations.Parameter(a.setter(),a.type(),rule));
            }
            map.put(sql,List.copyOf(merged));
        });
        return Map.copyOf(map);
    }
    static ApprovedJdbcOperations combinedCandidateCatalog() {
        return new ApprovedJdbcOperations(combinedTemplates());
    }

    static ApprovedJdbcOperations imp02CdBusinessCatalog() {
        var business = new HashMap<>(combinedTemplates());
        business.remove(BOOTSTRAP_AUDIT);
        return new ApprovedJdbcOperations(business);
    }

    static ApprovedJdbcOperations imp02CdBootstrapCatalog() {
        var management = templates();
        var insert = new java.util.ArrayList<>(management.get(INSERT));
        insert.set(3, txt("ADMIN"::equals));
        return new ApprovedJdbcOperations(Map.of(
                LOCK_ALL, management.get(LOCK_ALL),
                LOCK_LOGIN, management.get(LOCK_LOGIN),
                INSERT, insert,
                BOOTSTRAP_AUDIT, management.get(BOOTSTRAP_AUDIT)));
    }
}
