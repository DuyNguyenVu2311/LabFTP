package doanmonhoc;

import doanmonhoc.ui.ClientFrame;
import doanmonhoc.ui.LoginFrame;
import doanmonhoc.ui.ServerFrame;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;

/**
 * Kiểm thử khởi tạo 3 cửa sổ Swing trên EDT và xuất ảnh PNG để kiểm tra bố cục thực tế.
 */
public final class SwingUiSmokeTest {
    public static void main(String[] args) throws Exception {
        Path outDir = args.length > 0 ? Path.of(args[0]) : Files.createTempDirectory("labftp_ui_");
        Files.createDirectories(outDir);

        SwingUtilities.invokeAndWait(() -> {
            try {
                captureFrame(new LoginFrame(), outDir.resolve("swing-login.png"));
                captureFrame(new ServerFrame(), outDir.resolve("swing-server.png"));
                captureFrame(new ClientFrame(null, "127.0.0.1", 2121, "sv01"), outDir.resolve("swing-client.png"));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });

        assert Files.size(outDir.resolve("swing-login.png")) > 1000 : "Ảnh LoginFrame quá nhỏ";
        assert Files.size(outDir.resolve("swing-server.png")) > 1000 : "Ảnh ServerFrame quá nhỏ";
        assert Files.size(outDir.resolve("swing-client.png")) > 1000 : "Ảnh ClientFrame quá nhỏ";
        System.out.println("PASS: SwingUiSmokeTest (3/3 PNG -> " + outDir + ")");
    }

    private static void captureFrame(JFrame frame, Path outputPng) throws Exception {
        try {
            frame.pack();
            java.awt.Container content = frame.getContentPane();
            int w = Math.max(content.getWidth(), frame.getWidth());
            int h = Math.max(content.getHeight(), frame.getHeight());
            content.setSize(w, h);
            content.doLayout();
            content.validate();
            BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g2 = img.createGraphics();
            content.printAll(g2);
            g2.dispose();
            ImageIO.write(img, "png", outputPng.toFile());
        } finally {
            frame.dispose();
        }
    }
}
