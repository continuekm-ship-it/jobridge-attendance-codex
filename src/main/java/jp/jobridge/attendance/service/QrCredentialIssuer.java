package jp.jobridge.attendance.service;

/** PORTFOLIO DEMO. Web-facing contract for issuing / reissuing a user's QR credential. The raw token is returned once and kept nowhere. */
public interface QrCredentialIssuer {
    enum Status { ISSUED, REISSUED, REFUSED, UNKNOWN }
    enum Held { NONE, ACTIVE, UNKNOWN }
    record Result(Status status, String token) {
        @Override public String toString() { return "QrIssueResult[" + status + "]"; }
    }
    boolean available();
    Held held(long userId);
    Result issueOrReissue(long staffId, long authVersion, long userId);
}
