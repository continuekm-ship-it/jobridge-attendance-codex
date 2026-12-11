package jp.jobridge.attendance.service;

import java.time.LocalDate;

/** 利用者入力のDB非依存検証。保存・検索SQL・画面制御は扱わない。 */
public final class UserInputPolicy {
    private static final int MAX_CODE_POINTS = 100;

    public enum Result {
        VALID,
        REQUIRED,
        TOO_LONG,
        INVALID_FORMAT,
        INVALID_PERIOD,
        // 半角・全角空白以外のみの入力は業務仕様の確認対象。
        UNDECIDED_WHITESPACE
    }

    /** 正常な氏名だけを正規化する。不正入力は切り捨てない。 */
    public String normalizeName(String name) {
        requireValid(validateName(name));
        return trimApprovedSpaces(name);
    }

    /** 任意入力のフリガナ。未入力・半角/全角空白のみならnull。 */
    public String normalizeKana(String kana) {
        requireValid(validateKana(kana));
        String normalized = trimApprovedSpaces(kana);
        return normalized == null || normalized.isEmpty() ? null : normalized;
    }

    public Result validateName(String name) {
        return validateText(name, true);
    }

    public Result validateKana(String kana) {
        return validateText(kana, false);
    }

    /** 開始日は必須。終了日は任意。日付の両端を含む期間を許容する。 */
    public Result validatePeriod(LocalDate startDate, LocalDate endDate) {
        if (startDate == null) {
            return Result.REQUIRED;
        }
        return endDate != null && endDate.isBefore(startDate)
                ? Result.INVALID_PERIOD : Result.VALID;
    }

    /** 検索文字列の形式と長さのみ。LIKEのエスケープは後続Repositoryの責務。 */
    public Result validateSearch(String search) {
        return validateText(search, false);
    }

    private static Result validateText(String raw, boolean required) {
        if (raw == null) {
            return required ? Result.REQUIRED : Result.VALID;
        }
        // 正規化前に検査し、不正文字が除去によって見えなくなることを防ぐ。
        if (containsInvalidCharacter(raw)) {
            return Result.INVALID_FORMAT;
        }
        String normalized = trimApprovedSpaces(raw);
        if (normalized.isEmpty()) {
            return required ? Result.REQUIRED : Result.VALID;
        }
        // 未決の空白のみの入力を正常値・空欄に決めつけない。
        if (normalized.codePoints().allMatch(cp ->
                Character.isWhitespace(cp) || Character.isSpaceChar(cp))) {
            return Result.UNDECIDED_WHITESPACE;
        }
        return normalized.codePointCount(0, normalized.length()) > MAX_CODE_POINTS
                ? Result.TOO_LONG : Result.VALID;
    }

    private static boolean containsInvalidCharacter(String value) {
        for (int i = 0; i < value.length();) {
            char ch = value.charAt(i);
            if (Character.isHighSurrogate(ch)) {
                if (i + 1 >= value.length()
                        || !Character.isLowSurrogate(value.charAt(i + 1))) {
                    return true;
                }
            } else if (Character.isLowSurrogate(ch)) {
                return true;
            }
            int cp = value.codePointAt(i);
            if (Character.isISOControl(cp) || cp == 0x2028 || cp == 0x2029) {
                return true;
            }
            i += Character.charCount(cp);
        }
        return false;
    }

    private static String trimApprovedSpaces(String value) {
        if (value == null) {
            return null;
        }
        int start = 0;
        int end = value.length();
        while (start < end && isApprovedSpace(value.charAt(start))) {
            start++;
        }
        while (end > start && isApprovedSpace(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(start, end);
    }

    private static boolean isApprovedSpace(char ch) {
        return ch == ' ' || ch == '\u3000';
    }

    private static void requireValid(Result result) {
        if (result != Result.VALID) {
            // 入力値そのものを例外メッセージに含めない。
            throw new IllegalArgumentException(result.name());
        }
    }
}
