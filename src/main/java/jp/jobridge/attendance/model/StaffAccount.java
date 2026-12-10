package jp.jobridge.attendance.model;

/** Immutable account; never include credential material in diagnostic output. */
public final class StaffAccount {
    private final long id;
    private final String loginId;
    private final String name;
    private final String passwordHash;
    private final StaffRole role;
    private final boolean active;
    private final boolean mustChangePassword;
    private final int failedLoginCount;
    private final Long lockedUntilEpochMs;
    private final long authVersion;
    private final long version;
    private final long createdAtEpochMs;
    private final long updatedAtEpochMs;

    public StaffAccount(long id, String loginId, String name, String passwordHash,
            StaffRole role, boolean active, boolean mustChangePassword,
            int failedLoginCount, Long lockedUntilEpochMs, long authVersion,
            long version, long createdAtEpochMs, long updatedAtEpochMs) {
        if (id < 1 || authVersion < 1 || version < 1 || failedLoginCount < 0
                || failedLoginCount > 5
                || ((failedLoginCount == 5) != (lockedUntilEpochMs != null))
                || loginId == null || !loginId.matches("[a-z0-9._-]{1,64}")
                || name == null || name.codePoints().allMatch(cp -> Character.isWhitespace(cp) || Character.isSpaceChar(cp)) || name.codePointCount(0, name.length()) > 100
                || passwordHash == null || passwordHash.isBlank()
                || passwordHash.codePointCount(0, passwordHash.length()) > 512
                || role == null || createdAtEpochMs < 0 || updatedAtEpochMs < createdAtEpochMs
                || (lockedUntilEpochMs != null && lockedUntilEpochMs < 0)) {
            throw new IllegalArgumentException("INVALID_STAFF_ACCOUNT");
        }
        this.id = id;
        this.loginId = loginId;
        this.name = name;
        this.passwordHash = passwordHash;
        this.role = role;
        this.active = active;
        this.mustChangePassword = mustChangePassword;
        this.failedLoginCount = failedLoginCount;
        this.lockedUntilEpochMs = lockedUntilEpochMs;
        this.authVersion = authVersion;
        this.version = version;
        this.createdAtEpochMs = createdAtEpochMs;
        this.updatedAtEpochMs = updatedAtEpochMs;
    }

    public long id() { return id; }
    public String loginId() { return loginId; }
    public String name() { return name; }
    public String passwordHash() { return passwordHash; }
    public StaffRole role() { return role; }
    public boolean active() { return active; }
    public boolean mustChangePassword() { return mustChangePassword; }
    public int failedLoginCount() { return failedLoginCount; }
    public Long lockedUntilEpochMs() { return lockedUntilEpochMs; }
    public long authVersion() { return authVersion; }
    public long version() { return version; }
    public long createdAtEpochMs() { return createdAtEpochMs; }
    public long updatedAtEpochMs() { return updatedAtEpochMs; }

    @Override public String toString() { return "StaffAccount[REDACTED]"; }
}
