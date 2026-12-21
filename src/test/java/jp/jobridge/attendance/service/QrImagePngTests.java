package jp.jobridge.attendance.service;

import static org.junit.jupiter.api.Assertions.*;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import java.io.ByteArrayInputStream;
import java.util.Base64;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class QrImagePngTests {
    @Test void theDataUriDecodesBackToTheToken() throws Exception {
        String token = new QrTokenGenerator().generate();
        String uri = QrImagePng.dataUri(token, 360);
        assertTrue(uri.startsWith("data:image/png;base64,"));
        var image = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(uri.substring("data:image/png;base64,".length()))));
        assertEquals(360, image.getWidth());
        var bitmap = new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(image.getWidth(), image.getHeight(), image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth()))));
        assertEquals(token, new MultiFormatReader().decode(bitmap).getText());
    }
    @Test void emptyTokenIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> QrImagePng.dataUri("", 360));
        assertThrows(IllegalArgumentException.class, () -> QrImagePng.dataUri(null, 360));
    }
}
