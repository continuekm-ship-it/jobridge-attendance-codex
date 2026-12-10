package jp.jobridge.attendance.dto;

import jp.jobridge.attendance.model.StaffRole;

/** No credential material in list projections. */
public record StaffSummary(long id, String loginId, String name, StaffRole role,
        boolean active, long version) {
    public StaffSummary {
        if (id < 1 || version < 1 || role == null || loginId == null
                || !loginId.matches("[a-z0-9._-]{1,64}") || name == null || name.codePoints().allMatch(cp -> Character.isWhitespace(cp) || Character.isSpaceChar(cp))
                || name.codePointCount(0, name.length()) > 100)
            throw new IllegalArgumentException("INVALID_STAFF_SUMMARY");
    }
}
