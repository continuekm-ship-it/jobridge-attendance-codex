package jp.jobridge.attendance.service;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.Map;
import javax.imageio.ImageIO;

/** PORTFOLIO DEMO. Renders a token as a black-on-white QR PNG (4-module quiet zone) and returns it as a data URI. Nothing is written to disk. */
public final class QrImagePng {
    private QrImagePng() { }
    public static String dataUri(String token, int sizePx) {
        if (token == null || token.isEmpty()) throw new IllegalArgumentException("empty token");
        try {
            BitMatrix m = new QRCodeWriter().encode(token, BarcodeFormat.QR_CODE, sizePx, sizePx,
                    Map.of(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M, EncodeHintType.MARGIN, 4, EncodeHintType.CHARACTER_SET, "UTF-8"));
            var image = new BufferedImage(m.getWidth(), m.getHeight(), BufferedImage.TYPE_INT_RGB);
            for (int x = 0; x < m.getWidth(); x++) for (int y = 0; y < m.getHeight(); y++) image.setRGB(x, y, m.get(x, y) ? 0x000000 : 0xFFFFFF);
            var out = new ByteArrayOutputStream();
            ImageIO.write(image, "png", out);
            return "data:image/png;base64," + Base64.getEncoder().encodeToString(out.toByteArray());
        } catch (Exception failure) { throw new IllegalStateException("QR_IMAGE_FAILED"); }
    }
}
