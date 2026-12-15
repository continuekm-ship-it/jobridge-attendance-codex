package jp.jobridge.attendance.service;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

/** 同一内容照合用。形式検証のみ、署名・認可・永続化を代替しない。 */
public final class QrRequestFingerprint {
    private static final byte[] DOMAIN = "JOBRIDGE:QR:FINGERPRINT:V1\0".getBytes(StandardCharsets.US_ASCII);
    public String compute(long terminalId, String requestId, String token) {
        if (terminalId <= 0 || !QrTokenGenerator.canonical(requestId, 77, 103) || !QrTokenGenerator.canonical(token, 32, 43))
            throw new IllegalArgumentException("INVALID_FINGERPRINT_INPUT");
        byte[] id = requestId.getBytes(StandardCharsets.US_ASCII), qr = token.getBytes(StandardCharsets.US_ASCII);
        byte[] input = ByteBuffer.allocate(DOMAIN.length + 8 + 4 + id.length + 4 + qr.length)
                .order(ByteOrder.BIG_ENDIAN).put(DOMAIN).putLong(terminalId).putInt(id.length).put(id)
                .putInt(qr.length).put(qr).array();
        return HexFormat.of().formatHex(QrTokenGenerator.sha256(input));
    }
}
