package jp.jobridge.attendance.service;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** 独立した署名形式・期限検証。鍵管理、信頼時刻、予約、実行権、DBは別責務。
 * 検証合格は打刻許可でも保存結果の返却許可でもない。未接続の先行部品。 */
public final class QrRequestIdService {
    private static final byte VERSION = 1;
    private static final int BODY_BYTES = 45;
    private static final byte[] DOMAIN = "JOBRIDGE:QR:REQUEST-ID:V1\0".getBytes(StandardCharsets.US_ASCII);
    private static final SecureRandom RANDOM = new SecureRandom();
    public static final long NEW_LIMIT_MS = 30_000L;
    public static final long RESULT_LIMIT_MS = 86_340_000L;
    public enum Purpose { NEW_REQUEST, FINAL_RESULT_LOOKUP }
    public enum Validation { VALID_FORMAT_SIGNATURE_AND_AGE, INVALID, KEY_UNAVAILABLE, OLD_KEY_NEW_REQUEST, FUTURE, EXPIRED }

    /** 外部鍵管理から与えられる鍵と世代。鍵の生成・保存・更新は行わない。 */
    public static final class KeyMaterial {
        private final long id;
        private final byte[] bytes;
        private final boolean current;
        public KeyMaterial(long id, byte[] bytes, boolean current) {
            if (id <= 0 || id > 0xFFFF_FFFFL || bytes == null || bytes.length != 32) throw new IllegalArgumentException("INVALID_KEY_MATERIAL");
            this.id = id; this.bytes = bytes.clone(); this.current = current;
        }
        @Override public String toString() { return "QrKeyMaterial[REDACTED]"; }
    }

    /** 予約を永続化しcommitを確認するまで呼出元はIDを外部へ返してはならない。 */
    public String issue(long terminalId, long terminalVersion, long trustedEpochMs, KeyMaterial key) {
        if (terminalId <= 0 || terminalVersion <= 0 || trustedEpochMs < 0 || key == null || !key.current)
            throw new IllegalArgumentException("INVALID_REQUEST_ID_INPUT");
        byte[] nonce = new byte[16]; RANDOM.nextBytes(nonce);
        byte[] body = ByteBuffer.allocate(BODY_BYTES).order(ByteOrder.BIG_ENDIAN)
                .put(VERSION).putInt((int) key.id).putLong(terminalId).putLong(terminalVersion)
                .putLong(trustedEpochMs).put(nonce).array();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(
                ByteBuffer.allocate(77).put(body).put(sign(body, key)).array());
    }

    public boolean validateFormat(String requestId) { return QrTokenGenerator.canonical(requestId, 77, 103); }

    /** 信頼済み・巻戻り防止済みの期限判定時刻を必ず使用。鍵選択は外部管理の責務。
     * 旧鍵は確定結果照会だけに利用可。行の存在・指紋・認証・停止状態は別途照合。 */
    public Validation verify(String requestId, long terminalId, long terminalVersion, long trustedEpochMs,
                             Purpose purpose, KeyMaterial key) {
        if (terminalId <= 0 || terminalVersion <= 0 || trustedEpochMs < 0 || purpose == null || !validateFormat(requestId))
            return Validation.INVALID;
        byte[] all = Base64.getUrlDecoder().decode(requestId);
        ByteBuffer input = ByteBuffer.wrap(all).order(ByteOrder.BIG_ENDIAN);
        byte version = input.get(); long keyId = Integer.toUnsignedLong(input.getInt());
        long terminal = input.getLong(), generation = input.getLong(), issued = input.getLong();
        if (version != VERSION || keyId <= 0 || terminal != terminalId || generation != terminalVersion || issued < 0)
            return Validation.INVALID;
        if (key == null || key.id != keyId) return Validation.KEY_UNAVAILABLE;
        byte[] body = Arrays.copyOf(all, BODY_BYTES);
        if (!MessageDigest.isEqual(sign(body, key), Arrays.copyOfRange(all, BODY_BYTES, all.length))) return Validation.INVALID;
        if (purpose == Purpose.NEW_REQUEST && !key.current) return Validation.OLD_KEY_NEW_REQUEST;
        if (issued > trustedEpochMs) return Validation.FUTURE;
        long age = trustedEpochMs - issued; // 両値非負・順序確認済み、overflowなし
        long limit = purpose == Purpose.NEW_REQUEST ? NEW_LIMIT_MS : RESULT_LIMIT_MS;
        return age < limit ? Validation.VALID_FORMAT_SIGNATURE_AND_AGE : Validation.EXPIRED;
    }

    private static byte[] sign(byte[] body, KeyMaterial key) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.bytes, "HmacSHA256"));
            mac.update(DOMAIN); return mac.doFinal(body);
        } catch (GeneralSecurityException ex) { throw new IllegalStateException("QR_HMAC_UNAVAILABLE", ex); }
    }
}
