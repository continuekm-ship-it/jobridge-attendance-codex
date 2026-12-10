package jp.jobridge.attendance.service;

public final class StaffInputPolicy {
    public enum Result { VALID, REQUIRED, TOO_LONG, INVALID_FORMAT }

    public Result validateLoginId(String loginId) {
        if (loginId == null || loginId.isEmpty()) return Result.REQUIRED;
        if (loginId.codePointCount(0, loginId.length()) > 64) return Result.TOO_LONG;
        return loginId.matches("[a-z0-9._-]{1,64}") ? Result.VALID : Result.INVALID_FORMAT;
    }

    public Result validateName(String name) {
        if (name == null || name.codePoints().allMatch(cp -> Character.isWhitespace(cp) || Character.isSpaceChar(cp))) return Result.REQUIRED;
        return name.codePointCount(0, name.length()) > 100 ? Result.TOO_LONG : Result.VALID;
    }
}
