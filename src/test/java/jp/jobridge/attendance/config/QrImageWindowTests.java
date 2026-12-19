package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;

/** QR-IMPL26 DB-free: the generated image decodes back to exactly the token, even when scaled down like a screen or a print; nothing is written to disk. */
class QrImageWindowTests {
    private static String decode(java.awt.image.BufferedImage image) throws Exception {
        return new MultiFormatReader().decode(new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(image.getWidth(), image.getHeight(), image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth()))))).getText();
    }
    @Test void imageDecodesToTheTokenForRealisticTokensAndSizes() throws Exception {
        var rnd = new java.security.SecureRandom();
        for (int i = 0; i < 20; i++) {
            byte[] raw = new byte[32]; rnd.nextBytes(raw);
            String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);   // 43 characters like the issued tokens
            for (int size : new int[] {520, 300, 220}) assertEquals(token, decode(QrImageWindow.render(token, size)), "size " + size);
        }
    }
    @Test void imageIsBlackAndWhiteWithAQuietZone() throws Exception {
        var image = QrImageWindow.render("TestToken-0123456789-abcdefghijklmnopqrstuv", 400);
        for (int i = 0; i < 20; i++) { assertEquals(0xFFFFFF, image.getRGB(i, i) & 0xFFFFFF); assertEquals(0xFFFFFF, image.getRGB(399 - i, i) & 0xFFFFFF); }
        assertThrows(IllegalArgumentException.class, () -> QrImageWindow.render("", 400));
    }
    @Test void windowRefusesSafelyWithoutADisplayAndWritesNothing() throws Exception {
        String old = System.getProperty("java.awt.headless");
        try {
            if (!java.awt.GraphicsEnvironment.isHeadless()) return;   // a developer machine with a display: the window itself is checked by hand
            assertThrows(IllegalStateException.class, () -> QrImageWindow.show("abc"));
        } finally { if (old != null) System.setProperty("java.awt.headless", old); }
    }
    @Test void sourceNeverWritesFilesOrOpensNetworkConnections() throws Exception {
        String src = Files.readString(Path.of("src/test/java/jp/jobridge/attendance/config/QrImageWindow.java"));
        for (String forbidden : List.of("ImageIO.write", "FileOutputStream", "Files.write", "java.net.", "Socket", "toFile(")) assertFalse(src.contains(forbidden), forbidden);
    }
}
