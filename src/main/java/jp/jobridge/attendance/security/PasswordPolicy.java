package jp.jobridge.attendance.security;

public final class PasswordPolicy {
    public enum Result { VALID, REQUIRED, TOO_SHORT, TOO_LONG, CONFIRMATION_MISMATCH, INVALID_FORMAT }
    public static final int MIN_LENGTH = 15;
    public static final int MAX_LENGTH = 128;

    public Result validateNewPassword(String password) {
        Result result = validateLoginInput(password);
        if (result != Result.VALID) return result;
        return password.codePointCount(0, password.length()) < MIN_LENGTH
                ? Result.TOO_SHORT : Result.VALID;
    }

    public Result validateConfirmation(String password, String confirmation) {
        Result result = validateNewPassword(password);
        if (result != Result.VALID) return result;
        result = validateNewPassword(confirmation);
        if (result != Result.VALID) return result;
        return password.equals(confirmation) ? Result.VALID : Result.CONFIRMATION_MISMATCH;
    }

    public Result validateLoginInput(String password) {
        if (password == null || password.isEmpty()) return Result.REQUIRED;
        if (password.codePoints().anyMatch(cp -> cp >= Character.MIN_SURROGATE
                && cp <= Character.MAX_SURROGATE)) return Result.INVALID_FORMAT;
        return password.codePointCount(0, password.length()) > MAX_LENGTH
                ? Result.TOO_LONG : Result.VALID;
    }
}
