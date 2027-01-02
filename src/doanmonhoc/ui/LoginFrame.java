package doanmonhoc.ui;

import doanmonhoc.client.FtpClientCore;
import doanmonhoc.common.Protocol;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;

/**
 * Màn hình đăng nhập Mini-FTP Client (tương thích NetBeans GUI Builder .form).
 */
public class LoginFrame extends javax.swing.JFrame {
    private JTextField txtHost;
    private JTextField txtPort;
    private JTextField txtUsername;
    private JPasswordField txtPassword;
    private JLabel lblError;
    private JButton btnConnect;

    public LoginFrame() {
        Theme.installLookAndFeel();
        initComponents();
        buildUi();
        setLocationRelativeTo(null);
    }

    @SuppressWarnings("unchecked")
    // <editor-fold defaultstate="collapsed" desc="Generated Code">//GEN-BEGIN:initComponents
    private void initComponents() {

        rootPanel = new javax.swing.JPanel();

        setDefaultCloseOperation(javax.swing.WindowConstants.DISPOSE_ON_CLOSE);
        setTitle("Đăng nhập LabFTP");
        setResizable(false);

        rootPanel.setLayout(new java.awt.BorderLayout());
        getContentPane().add(rootPanel, java.awt.BorderLayout.CENTER);

        pack();
    }// </editor-fold>//GEN-END:initComponents

    private void buildUi() {
        rootPanel.setBackground(Theme.BG);
        rootPanel.setBorder(BorderFactory.createEmptyBorder(24, 24, 24, 24));

        JPanel card = new JPanel();
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.setBackground(Theme.SURFACE);
        card.setBorder(Theme.cardBorder(24));
        card.setPreferredSize(new Dimension(380, 320));

        JLabel title = new JLabel("Đăng nhập LabFTP");
        title.setFont(Theme.FONT_TITLE);
        title.setForeground(Theme.TEXT_PRIMARY);
        title.setAlignmentX(LEFT_ALIGNMENT);

        JLabel subtitle = new JLabel("Kết nối tới máy chủ truyền tệp phòng lab");
        subtitle.setFont(Theme.FONT_SMALL);
        subtitle.setForeground(Theme.TEXT_MUTED);
        subtitle.setAlignmentX(LEFT_ALIGNMENT);

        JPanel form = new JPanel(new GridBagLayout());
        form.setBackground(Theme.SURFACE);
        form.setAlignmentX(LEFT_ALIGNMENT);

        txtHost = new JTextField("127.0.0.1");
        Theme.styleField(txtHost, true);
        txtPort = new JTextField(String.valueOf(Protocol.DEFAULT_PORT));
        Theme.styleField(txtPort, true);
        txtUsername = new JTextField("sv01");
        Theme.styleField(txtUsername, false);
        txtPassword = new JPasswordField();
        Theme.styleField(txtPassword, false);

        GridBagConstraints g = new GridBagConstraints();
        g.fill = GridBagConstraints.HORIZONTAL;
        g.insets = new Insets(4, 0, 4, 8);
        g.gridx = 0;
        g.gridy = 0;
        g.weightx = 0.7;
        form.add(fieldLabel("Địa chỉ máy chủ"), g);
        g.gridx = 1;
        g.weightx = 0.3;
        g.insets = new Insets(4, 0, 4, 0);
        form.add(fieldLabel("Cổng"), g);

        g.gridx = 0;
        g.gridy = 1;
        g.weightx = 0.7;
        g.insets = new Insets(0, 0, 12, 8);
        form.add(txtHost, g);
        g.gridx = 1;
        g.weightx = 0.3;
        g.insets = new Insets(0, 0, 12, 0);
        form.add(txtPort, g);

        g.gridx = 0;
        g.gridy = 2;
        g.gridwidth = 2;
        g.insets = new Insets(0, 0, 4, 0);
        form.add(fieldLabel("Tên đăng nhập"), g);
        g.gridy = 3;
        g.insets = new Insets(0, 0, 12, 0);
        form.add(txtUsername, g);

        g.gridy = 4;
        g.insets = new Insets(0, 0, 4, 0);
        form.add(fieldLabel("Mật khẩu"), g);
        g.gridy = 5;
        g.insets = new Insets(0, 0, 8, 0);
        form.add(txtPassword, g);

        lblError = new JLabel(" ");
        lblError.setFont(Theme.FONT_SMALL);
        lblError.setForeground(Theme.RED);
        lblError.setAlignmentX(LEFT_ALIGNMENT);

        btnConnect = Theme.primaryButton("Kết nối");
        btnConnect.setAlignmentX(LEFT_ALIGNMENT);
        btnConnect.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
        btnConnect.addActionListener(e -> doLogin());

        getRootPane().setDefaultButton(btnConnect);

        card.add(title);
        card.add(Box.createVerticalStrut(4));
        card.add(subtitle);
        card.add(Box.createVerticalStrut(16));
        card.add(form);
        card.add(lblError);
        card.add(Box.createVerticalStrut(8));
        card.add(btnConnect);

        rootPanel.add(card, BorderLayout.CENTER);
        pack();
    }

    private static JLabel fieldLabel(String text) {
        JLabel l = new JLabel(text);
        l.setFont(Theme.FONT_SMALL);
        l.setForeground(Theme.TEXT_SECONDARY);
        return l;
    }

    private void doLogin() {
        String host = txtHost.getText().trim();
        String portRaw = txtPort.getText().trim();
        String user = txtUsername.getText().trim();
        String pass = new String(txtPassword.getPassword());

        if (host.isEmpty() || user.isEmpty() || pass.isEmpty()) {
            lblError.setText("Cần nhập địa chỉ máy chủ, tên đăng nhập và mật khẩu");
            return;
        }
        int port;
        try {
            port = Integer.parseInt(portRaw);
            if (port < 1 || port > 65535) {
                throw new NumberFormatException();
            }
        } catch (NumberFormatException e) {
            lblError.setText("Cổng phải là số nguyên từ 1 đến 65535");
            return;
        }

        lblError.setText(" ");
        btnConnect.setEnabled(false);
        btnConnect.setText("Đang kết nối...");

        new SwingWorker<FtpClientCore, Void>() {
            private String errorMsg;

            @Override
            protected FtpClientCore doInBackground() {
                FtpClientCore client = new FtpClientCore();
                try {
                    client.connect(host, port);
                    try {
                        client.login(user, pass);
                    } catch (FtpClientCore.CodeRequiredException need) {
                        client.sendCode();
                        askCode(client, need.email);
                    }
                    return client;
                } catch (IOException ex) {
                    client.close();
                    errorMsg = ex.getMessage();
                    return null;
                }
            }

            @Override
            protected void done() {
                btnConnect.setEnabled(true);
                btnConnect.setText("Kết nối");
                try {
                    FtpClientCore client = get();
                    if (client == null) {
                        lblError.setText(errorMsg == null ? "Không kết nối được máy chủ" : errorMsg);
                        return;
                    }
                    ClientFrame frame = new ClientFrame(client, host, port, user);
                    frame.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
                    frame.setVisible(true);
                    dispose();
                } catch (Exception ex) {
                    lblError.setText("Lỗi khởi tạo phiên: " + ex.getMessage());
                }
            }
        }.execute();
    }

    /** Gọi từ luồng nền: hỏi mã 6 số tới khi đúng, sai 5 lần hoặc người dùng hủy. */
    private void askCode(FtpClientCore client, String email) throws IOException {
        String question = "Nhập mã 6 số vừa gửi tới " + email;
        while (true) {
            String[] typed = new String[1];
            String text = question;
            try {
                SwingUtilities.invokeAndWait(() -> typed[0] = JOptionPane.showInputDialog(this, text, "Xác thực hai lớp", JOptionPane.QUESTION_MESSAGE));
            } catch (InterruptedException | InvocationTargetException e) {
                throw new IOException("Không hiển thị được hộp thoại", e);
            }
            if (typed[0] == null) {
                throw new IOException("Đã hủy đăng nhập");
            }
            try {
                client.confirmCode(typed[0].trim());
                return;
            } catch (IOException e) {
                if (!String.valueOf(e.getMessage()).contains("Wrong code")) {
                    throw e;
                }
                question = "Mã chưa đúng. Nhập lại mã 6 số vừa gửi tới " + email;
            }
        }
    }

    // Variables declaration - do not modify//GEN-BEGIN:variables
    private javax.swing.JPanel rootPanel;
    // End of variables declaration//GEN-END:variables
}
