package jp.jobridge.attendance.service;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import jp.jobridge.attendance.dto.QrPunchResult;
import jp.jobridge.attendance.model.Terminal;
import jp.jobridge.attendance.repository.QrPunchRepository;

/** 表示専用。呼出元が認証・結果の真正性を確立した後の値だけを渡す。
 * このクラスは受付許可、ACK、通信、DB操作、通知音、再試行を一切行わない。 */
public final class QrWebPresentation {
    private static final DateTimeFormatter JST = DateTimeFormatter.ofPattern("uuuu/MM/dd HH:mm:ss", java.util.Locale.ROOT)
            .withZone(ZoneId.of("Asia/Tokyo"));
    public enum CredentialState { UNKNOWN, ACTIVE, INACTIVE }
    public record PunchView(String heading, String name, String time, String message) {
        @Override public String toString() { return "PunchView[REDACTED]"; }
    }
    public record TerminalView(String name, String expiry, String status) {
        @Override public String toString() { return "TerminalView[REDACTED]"; }
    }
    public PunchView stopped() {
        return new PunchView("受付停止中", "", "", "職員にお問い合わせください。");
    }
    private PunchView unknown() {
        return new PunchView("結果未確認", "", "", "再打刻せず、職員にお問い合わせください。");
    }
    public PunchView fromWrite(QrPunchRepository.WriteResult write) {
        if (write == null) return unknown();
        return switch (write.outcome()) {
            case COMMITTED -> confirmed(write.finalResult());
            case NOT_STARTED -> new PunchView("処理未開始", "", "", "再打刻せず、職員にお問い合わせください。");
            case ROLLED_BACK -> new PunchView("保存されませんでした", "", "", "再打刻せず、職員にお問い合わせください。");
            case UNKNOWN -> unknown();
        };
    }
    public PunchView fromLookup(QrPunchRepository.LookupResult lookup) {
        if (lookup == null || lookup.state() != QrPunchRepository.LookupState.FOUND) return unknown();
        return confirmed(lookup.finalResult());
    }
    private PunchView confirmed(QrPunchResult result) {
        if (result == null) return unknown();
        if (result.code() != QrPunchResult.Code.SUCCESS) {
            return new PunchView("打刻受付不可", "", "", "職員にお問い合わせください。");
        }
        try {
            return new PunchView(result.type() == QrPunchResult.Type.CHECK_IN ? "通所開始" : "退所",
                    result.displayName(), JST.format(Instant.ofEpochSecond(result.actualAtEpochS())),
                    "受付再開は職員確認・正式な解除確認後です。");
        } catch (java.time.DateTimeException | ArithmeticException ex) { return unknown(); }
    }
    public String credential(CredentialState state) {
        if (state == null || state == CredentialState.UNKNOWN) return "未確認";
        return state == CredentialState.ACTIVE ? "有効資格あり" : "有効資格なし";
    }
    /** 管理画面の行表示。資格の真正性やguard READYを証明しない。 */
    public TerminalView terminal(Terminal row, Long trustedNowMs) {
        if (row == null) return new TerminalView("未確認", "―", "未確認");
        String expiry = JST.format(Instant.ofEpochMilli(row.expiresAtEpochMs()));
        String state;
        if (trustedNowMs == null || trustedNowMs < row.issuedAtEpochMs()
                || row.expiresAtEpochMs()-row.issuedAtEpochMs()!=TerminalAuthenticationService.LIFETIME_MS
                || row.revokedAtEpochMs()!=null && trustedNowMs<row.revokedAtEpochMs()) state="未確認";
        else if (!row.active()) state="失効";
        else if (trustedNowMs >= row.expiresAtEpochMs()) state="期限切れ";
        else if (row.expiresAtEpochMs()-trustedNowMs <= TerminalAuthenticationService.WARNING_MS) state="期限警告";
        else state="資格期限内";
        return new TerminalView(row.terminalName(), expiry, state);
    }
}
