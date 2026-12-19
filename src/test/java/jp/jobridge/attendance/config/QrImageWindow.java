package jp.jobridge.attendance.config;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.Map;
import javax.swing.*;

/**
 * QR-IMPL26: shows a newly issued QR token as a QR code image in a desktop window of the operator console process, and can print it.
 * The image exists only in memory and in the window; nothing is written to a file or sent over a network (CR-015). Closing the window discards it.
 * The token text is also printed on the console (shown once), so a headless or failing display never loses the credential.
 */
final class QrImageWindow {
    private QrImageWindow() { }

    /** A black-on-white QR code with a 4-module quiet zone, as required for reliable reading by a USB 2D scanner (also from a screen). */
    static BufferedImage render(String token, int sizePx) throws WriterException {
        if (token == null || token.isEmpty()) throw new IllegalArgumentException("empty token");
        BitMatrix matrix = new QRCodeWriter().encode(token, BarcodeFormat.QR_CODE, sizePx, sizePx,
                Map.of(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M, EncodeHintType.MARGIN, 4, EncodeHintType.CHARACTER_SET, "UTF-8"));
        var image = new BufferedImage(matrix.getWidth(), matrix.getHeight(), BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < matrix.getWidth(); x++) for (int y = 0; y < matrix.getHeight(); y++) image.setRGB(x, y, matrix.get(x, y) ? 0x000000 : 0xFFFFFF);
        return image;
    }

    static void show(String token) {
        if (GraphicsEnvironment.isHeadless()) throw new IllegalStateException("no display (java.awt.headless is true)");
        final BufferedImage image;
        try { image = render(token, 520); } catch (WriterException e) { throw new IllegalStateException("QR encode failed"); }
        SwingUtilities.invokeLater(() -> {
            var frame = new JFrame("JOBRIDGE QR（保存されません。閉じると消えます）");
            var label = new JLabel(new ImageIcon(image));
            var note = new JLabel("<html>このQRは今だけ表示されます。画像はファイルに保存されません。<br>印刷またはリーダーで読み取り、確認後にウィンドウを閉じてください。</html>");
            var print = new JButton("印刷");
            print.addActionListener(e -> print(image));
            var close = new JButton("閉じる");
            close.addActionListener(e -> frame.dispose());
            var buttons = new JPanel(); buttons.add(print); buttons.add(close);
            frame.setLayout(new BorderLayout(8, 8));
            frame.add(note, BorderLayout.NORTH); frame.add(label, BorderLayout.CENTER); frame.add(buttons, BorderLayout.SOUTH);
            frame.getContentPane().setBackground(Color.WHITE);
            frame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
            frame.pack(); frame.setLocationByPlatform(true); frame.setAlwaysOnTop(true); frame.setVisible(true);
        });
    }

    private static void print(BufferedImage image) {
        var job = java.awt.print.PrinterJob.getPrinterJob();
        job.setPrintable((g, page, index) -> {
            if (index > 0) return java.awt.print.Printable.NO_SUCH_PAGE;
            double side = Math.min(page.getImageableWidth(), page.getImageableHeight()) * 0.8;
            ((Graphics2D) g).translate(page.getImageableX(), page.getImageableY());
            g.drawImage(image, 0, 0, (int) side, (int) side, null);
            return java.awt.print.Printable.PAGE_EXISTS;
        });
        try { if (job.printDialog()) job.print(); } catch (java.awt.print.PrinterException e) { JOptionPane.showMessageDialog(null, "印刷できませんでした: " + e.getClass().getSimpleName()); }
    }
}
