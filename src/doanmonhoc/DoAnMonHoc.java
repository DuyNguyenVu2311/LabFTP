package doanmonhoc;

import doanmonhoc.common.AppConfig;
import doanmonhoc.ui.LoginFrame;
import doanmonhoc.ui.ServerFrame;
import doanmonhoc.ui.Theme;
import doanmonhoc.web.ServerControl;
import doanmonhoc.web.WebServer;
import java.awt.BorderLayout;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.GridLayout;
import java.io.IOException;
import java.net.URI;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;

/**
 * Điểm vào chính của dự án DoAnMonHoc: mở bản web tại localhost, hoặc cửa sổ Server, Client bằng Swing.
 */
public class DoAnMonHoc {
    private static WebServer web;

    public static void main(String[] args) {
        Theme.installLookAndFeel();
        SwingUtilities.invokeLater(() -> {
            JFrame launcher = new JFrame("LabFTP - Khởi chạy hệ thống");
            launcher.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
            launcher.setResizable(false);

            JPanel panel = new JPanel(new BorderLayout(12, 16));
            panel.setBackground(Theme.BG);
            panel.setBorder(BorderFactory.createEmptyBorder(24, 24, 24, 24));
            panel.setPreferredSize(new Dimension(400, 250));

            JPanel head = new JPanel(new GridLayout(2, 1, 0, 4));
            head.setBackground(Theme.BG);
            JLabel title = new JLabel("Hệ thống truyền tệp LabFTP");
            title.setFont(Theme.FONT_TITLE);
            title.setForeground(Theme.TEXT_PRIMARY);
            JLabel sub = new JLabel("Chọn chế độ khởi chạy trên máy này");
            sub.setFont(Theme.FONT_SMALL);
            sub.setForeground(Theme.TEXT_MUTED);
            head.add(title);
            head.add(sub);

            JPanel buttons = new JPanel(new GridLayout(3, 1, 0, 8));
            buttons.setBackground(Theme.BG);
            JButton btnWeb = Theme.primaryButton("Mở bản web");
            JButton btnServer = Theme.secondaryButton("Mở Mini-FTP Server");
            JButton btnClient = Theme.secondaryButton("Mở Mini-FTP Client");

            btnWeb.addActionListener(e -> sub.setText(openWeb()));
            btnServer.addActionListener(e -> {
                ServerFrame sf = new ServerFrame();
                sf.setVisible(true);
            });
            btnClient.addActionListener(e -> {
                LoginFrame lf = new LoginFrame();
                lf.setVisible(true);
            });

            buttons.add(btnWeb);
            buttons.add(btnServer);
            buttons.add(btnClient);

            panel.add(head, BorderLayout.NORTH);
            panel.add(buttons, BorderLayout.CENTER);
            launcher.setContentPane(panel);
            launcher.pack();
            launcher.setLocationRelativeTo(null);
            launcher.setVisible(true);
        });
    }

    /** Trả về dòng chữ hiện trên cửa sổ khởi chạy. Đóng cửa sổ đó thì bản web cũng tắt. */
    private static String openWeb() {
        try {
            if (web == null) {
                WebServer server = new WebServer(new ServerControl(AppConfig.loadDefault()));
                server.start(WebServer.DEFAULT_PORT);
                web = server;
            }
        } catch (IOException | IllegalArgumentException e) {
            return "Không mở được bản web: " + e.getMessage();
        }
        try {
            Desktop.getDesktop().browse(URI.create(web.getUrl()));
        } catch (IOException | UnsupportedOperationException e) {
            return "Tự mở trình duyệt và gõ: " + web.getUrl();
        }
        return "Đang chạy tại " + web.getUrl() + ". Giữ cửa sổ này mở.";
    }
}
