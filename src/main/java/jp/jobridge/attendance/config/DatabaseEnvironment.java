package jp.jobridge.attendance.config;

/** Fixed development contracts. A contract alone does not authorize an operation. */
public enum DatabaseEnvironment {
    HOME("3307"), SCHOOL("3306");

    public static final String SCHOOL_VERSION = "10.4.32-MariaDB";
    public static final String SCHOOL_DATADIR = "C:\\xampp\\mysql\\data";
    private final String port;

    DatabaseEnvironment(String port) { this.port = port; }

    public String port() { return port; }

    public String url(String profile) {
        if (!"dev".equals(profile) && !"test".equals(profile)) {
            throw new IllegalArgumentException("DB_TARGET_NOT_ALLOWED");
        }
        return "jdbc:mariadb://127.0.0.1:" + port + "/jobridge_attendance_" + profile;
    }

    public boolean matchesSchoolDirectory(String value) {
        if (this != SCHOOL || value == null) return false;
        String normalized = value.replace('/', '\\');
        if (normalized.endsWith("\\")) normalized = normalized.substring(0, normalized.length() - 1);
        return SCHOOL_DATADIR.equalsIgnoreCase(normalized);
    }

    public boolean matchesSchoolServer(String version, String directory) {
        return this == SCHOOL && SCHOOL_VERSION.equals(version) && matchesSchoolDirectory(directory);
    }
}
