package jp.jobridge.attendance.config;

/** QR-IMPL21 (candidate, unwired): the one fixed target of the separately approved local-integration entry.
 * There is no property, environment variable or profile that selects or overrides it. Host, port, schema and application account are constants;
 * the only runtime input is the application account's password, typed hidden on the person's PC. The administrator account is for the one-time
 * setup scripts only and is never used by the application pool. */
final class LocalIntegrationTarget {
    private LocalIntegrationTarget() {}
    static final String SCHEMA = "jobridge_attendance_local_it";
    static final String URL = "jdbc:mariadb://127.0.0.1:3307/" + SCHEMA;
    static final String APP = "jobridge_local_it_app";
    static final String ADMIN = "jobridge_local_it_admin";
    static final String VERSION = "10.11.20-MariaDB";
    static final String DATA_DIRECTORY = "C:\\dev\\codex\\mariadb-isolated\\data\\";
    /** Formal schema shape (approval A: V001-V006). */
    static final int TABLES = 15;
    static final int COLUMNS = 144;

    /** The two fixed servers the entry may be pointed at (selected by the entry's exact argument list, never by a property or variable). */
    record Profile(String label, String url, String version, String dataDirectory, DatabaseEnvironment environment) {
        String approval() { return "APPROVE LOCAL INTEGRATION " + label + " LOCAL_IT NONADMIN"; }
    }
    static final Profile HOME_PROFILE = new Profile("HOME", URL, VERSION, DATA_DIRECTORY, DatabaseEnvironment.HOME);
    /** QR-IMPL27: the school PC's existing XAMPP MariaDB (127.0.0.1:3306). Same dedicated schema and application account names as at home. */
    static final Profile SCHOOL_PROFILE = new Profile("SCHOOL", "jdbc:mariadb://127.0.0.1:3306/" + SCHEMA, DatabaseEnvironment.SCHOOL_VERSION,
            DatabaseEnvironment.SCHOOL_DATADIR + "\\", DatabaseEnvironment.SCHOOL);

    /** QR-IMPL30: a dedicated MariaDB 10.4.32 instance started from the school PC's XAMPP binaries with its OWN data directory on 127.0.0.1:3307 (the shared school server is never used).
     * Same port as the home server, but the exact version and data directory are checked on every connection, so the two profiles cannot be mixed up. */
    static final String SCHOOL_ISOLATED_DATA_DIRECTORY = "C:\\dev\\codex\\mariadb-school\\data\\";
    static final Profile SCHOOL_ISOLATED_PROFILE = new Profile("SCHOOL ISOLATED", URL, DatabaseEnvironment.SCHOOL_VERSION, SCHOOL_ISOLATED_DATA_DIRECTORY, DatabaseEnvironment.HOME);

    static DatabaseSessionValidator.Expected expected(Profile profile) {
        return new DatabaseSessionValidator.Expected(profile.version(), SCHEMA, APP + "@localhost", profile == SCHOOL_PROFILE ? DatabaseEnvironment.SCHOOL_DATADIR : profile.dataDirectory(),
                DatabaseSessionValidator.SQL_MODES, profile.environment());
    }

    static DatabaseSessionValidator.Expected expected() {
        return new DatabaseSessionValidator.Expected(VERSION, SCHEMA, APP + "@localhost", DATA_DIRECTORY,
                DatabaseSessionValidator.SQL_MODES, DatabaseEnvironment.HOME);
    }

    static void validate(String password) {
        if (password == null || password.isBlank()) throw new DatabaseConnectionValidator.Rejected(DatabaseConnectionValidator.Reason.MISSING_CONNECTION_SETTING);
    }
}
