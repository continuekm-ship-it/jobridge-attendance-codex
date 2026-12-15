package jp.jobridge.attendance.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/** QR原文の形式とハッシュのみ。保存・発行権限・画像生成は別責務。 */
public final class QrTokenGenerator {
    private static final SecureRandom RANDOM = new SecureRandom();

    public String generate() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public boolean validateFormat(String token) {
        return canonical(token, 32, 43);
    }

    public String hash(String token) {
        if (!validateFormat(token)) throw new IllegalArgumentException("INVALID_QR_TOKEN");
        return HexFormat.of().formatHex(sha256(token.getBytes(StandardCharsets.US_ASCII)));
    }

    static boolean canonical(String value, int bytes, int chars) {
        if (value == null || value.length() != chars || !value.matches("[A-Za-z0-9_-]+")) return false;
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(value);
            return decoded.length == bytes && Base64.getUrlEncoder().withoutPadding().encodeToString(decoded).equals(value);
        } catch (IllegalArgumentException ex) { return false; }
    }

    static byte[] sha256(byte[] value) {
        try { return MessageDigest.getInstance("SHA-256").digest(value); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException("SHA256_UNAVAILABLE", ex); }
    }
}
