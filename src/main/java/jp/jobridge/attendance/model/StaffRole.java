package jp.jobridge.attendance.model;

public enum StaffRole {
    ADMIN, STAFF;

    public static StaffRole fromDatabaseValue(String value) {
        if ("ADMIN".equals(value)) return ADMIN;
        if ("STAFF".equals(value)) return STAFF;
        throw new IllegalArgumentException("INVALID_STAFF_ROLE");
    }

    public String authorityName() { return "ROLE_" + name(); }
}
