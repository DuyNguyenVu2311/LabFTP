package doanmonhoc.ui;

import doanmonhoc.common.AppConfig;
import doanmonhoc.common.FileItem;
import doanmonhoc.common.HashUtil;
import doanmonhoc.common.NetworkUtil;
import doanmonhoc.common.Protocol;
import doanmonhoc.db.CachedDataStore;
import doanmonhoc.db.DataStore;
import doanmonhoc.db.InMemoryDataStore;
import doanmonhoc.db.PermissionRecord;
import doanmonhoc.db.TransferLogRecord;
import doanmonhoc.db.UserRecord;
import doanmonhoc.server.ClientSessionInfo;
import doanmonhoc.server.FileStorage;
import doanmonhoc.server.FtpServer;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.table.DefaultTableModel;

/**
 * Cửa sổ điều khiển Mini-FTP Server: giám sát kết nối, quản lý tài khoản và lịch sử Supabase.
 */
public class ServerFrame extends javax.swing.JFrame implements ClientSessionInfo.ServerListener {
    private JTextField txtPort;
    private JTextField txtRootDir;
    private JLabel lblServerStatus;
    private JLabel lblDbStatus;
    private JButton btnStartStop;

    private DefaultTableModel sessionModel;
    private JTextArea txtLog;

    private DefaultTableModel userModel;
    private JTable tblUsers;
    private JTextField txtNewUser;
    private JPasswordField txtNewPass;

    private List<PermissionRecord> permissions = List.of();

    private DefaultTableModel logModel;

    private DataStore dataStore;
    private FtpServer ftpServer;
    private int pasvMinPort = 2122;
    private int pasvMaxPort = 2140;

    public ServerFrame() {
        Theme.installLookAndFeel();
        initComponents();
        buildUi();
        loadConfigAndStore();
        setLocationRelativeTo(null);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                if (ftpServer != null && ftpServer.isRunning()) {
                    ftpServer.stop();
                }
            }
        });
    }

    @SuppressWarnings("unchecked")
    // <editor-fold defaultstate="collapsed" desc="Generated Code">//GEN-BEGIN:initComponents
    private void initComponents() {

        rootPanel = new javax.swing.JPanel();

        setDefaultCloseOperation(javax.swing.WindowConstants.DISPOSE_ON_CLOSE);
        setTitle("LabFTP Server - Bảng điều khiển phòng lab");

        rootPanel.setLayout(new java.awt.BorderLayout());
        getContentPane().add(rootPanel, java.awt.BorderLayout.CENTER);

        pack();
    }// </editor-fold>//GEN-END:initComponents

    private void buildUi() {
        rootPanel.setBackground(Theme.BG);
        rootPanel.setPreferredSize(new Dimension(1020, 680));

        // Thanh điều khiển trên cùng (2 hàng gọn, không bị cắt chữ)
        JPanel topBar = new JPanel(new BorderLayout(0, 8));
        topBar.setBackground(Theme.SURFACE);
        topBar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.BORDER),
                BorderFactory.createEmptyBorder(12, 16, 12, 16)));

        JPanel rowStatus = new JPanel(new BorderLayout(12, 0));
        rowStatus.setBackground(Theme.SURFACE);
        JPanel statusBadges = new JPanel(new FlowLayout(FlowLayout.LEFT, 16, 0));
        statusBadges.setBackground(Theme.SURFACE);
        lblServerStatus = new JLabel("Server đang dừng", VectorIcons.statusDot(Theme.TEXT_MUTED), JLabel.LEFT);
        lblServerStatus.setFont(Theme.FONT_UI_MEDIUM);
        lblServerStatus.setForeground(Theme.TEXT_PRIMARY);
        lblDbStatus = new JLabel("Đang kiểm tra DB...", VectorIcons.statusDot(Theme.AMBER), JLabel.LEFT);
        lblDbStatus.setFont(Theme.FONT_UI);
        lblDbStatus.setForeground(Theme.TEXT_SECONDARY);
        statusBadges.add(lblServerStatus);
        statusBadges.add(lblDbStatus);

        btnStartStop = Theme.primaryButton("Khởi động Server");
        btnStartStop.addActionListener(e -> toggleServer());
        rowStatus.add(statusBadges, BorderLayout.WEST);
        rowStatus.add(btnStartStop, BorderLayout.EAST);

        JPanel rowCfg = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        rowCfg.setBackground(Theme.SURFACE);
        JLabel lblPort = new JLabel("Cổng");
        lblPort.setFont(Theme.FONT_SMALL);
        txtPort = new JTextField(String.valueOf(Protocol.DEFAULT_PORT), 6);
        Theme.styleField(txtPort, true);

        JLabel lblRoot = new JLabel("Thư mục gốc");
        lblRoot.setFont(Theme.FONT_SMALL);
        txtRootDir = new JTextField("lab_storage", 34);
        Theme.styleField(txtRootDir, true);

        JButton btnBrowse = Theme.secondaryButton("Chọn thư mục");
        btnBrowse.addActionListener(e -> chooseRootDir());

        rowCfg.add(lblPort);
        rowCfg.add(txtPort);
        rowCfg.add(lblRoot);
        rowCfg.add(txtRootDir);
        rowCfg.add(btnBrowse);

        topBar.add(rowStatus, BorderLayout.NORTH);
        topBar.add(rowCfg, BorderLayout.SOUTH);

        // 3 Tab quản trị
        JTabbedPane tabs = new JTabbedPane();
        tabs.setFont(Theme.FONT_UI);
        tabs.addTab("Giám sát kết nối", buildMonitorTab());
        tabs.addTab("Quản lý tài khoản", buildUsersTab());
        tabs.addTab("Lịch sử Supabase", buildHistoryTab());

        rootPanel.add(topBar, BorderLayout.NORTH);
        rootPanel.add(tabs, BorderLayout.CENTER);
        pack();
    }

    private JPanel buildMonitorTab() {
        JPanel p = new JPanel(new BorderLayout());
        p.setBackground(Theme.BG);
        p.setBorder(BorderFactory.createEmptyBorder(12, 16, 16, 16));

        sessionModel = new DefaultTableModel(new String[]{"Phiên", "Địa chỉ IP", "Tài khoản", "Thư mục hiện tại", "Trạng thái"}, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        JTable tblSessions = new JTable(sessionModel);
        Theme.styleTable(tblSessions);

        txtLog = new JTextArea();
        txtLog.setEditable(false);
        txtLog.setFont(Theme.FONT_MONO);
        txtLog.setBackground(Theme.LOG_BG);
        txtLog.setForeground(Theme.LOG_FG);
        txtLog.setBorder(BorderFactory.createEmptyBorder(8, 12, 8, 12));

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, new JScrollPane(tblSessions), new JScrollPane(txtLog));
        split.setDividerLocation(260);
        split.setBorder(BorderFactory.createLineBorder(Theme.BORDER));
        p.add(split, BorderLayout.CENTER);
        return p;
    }

    private JPanel buildUsersTab() {
        JPanel p = new JPanel(new BorderLayout(0, 12));
        p.setBackground(Theme.BG);
        p.setBorder(BorderFactory.createEmptyBorder(12, 16, 16, 16));

        JPanel form = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 8));
        form.setBackground(Theme.SURFACE);
        form.setBorder(BorderFactory.createLineBorder(Theme.BORDER));

        txtNewUser = new JTextField(9);
        Theme.styleField(txtNewUser, false);
        txtNewPass = new JPasswordField(9);
        Theme.styleField(txtNewPass, false);

        JButton btnAdd = Theme.primaryButton("Tạo tài khoản sinh viên");
        btnAdd.addActionListener(e -> createStudentAccount());
        JButton btnToggleLock = Theme.secondaryButton("Khóa / Mở khóa");
        btnToggleLock.addActionListener(e -> toggleSelectedUserLock());
        JButton btnPermission = Theme.secondaryButton("Cấp quyền tải");
        btnPermission.addActionListener(e -> editSelectedUserPermission());
        JButton btnReload = Theme.secondaryButton("Tải lại");
        btnReload.setIcon(VectorIcons.refresh(Theme.TEXT_SECONDARY));
        btnReload.addActionListener(e -> reloadUsers());

        form.add(new JLabel("Tên đăng nhập"));
        form.add(txtNewUser);
        form.add(new JLabel("Mật khẩu"));
        form.add(txtNewPass);
        form.add(btnAdd);
        form.add(btnToggleLock);
        form.add(btnPermission);
        form.add(btnReload);

        userModel = new DefaultTableModel(new String[]{"Tên đăng nhập", "Vai trò", "Thư mục riêng", "Trạng thái", "Được tải tệp của", "Đang xin tải tệp của"}, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        tblUsers = new JTable(userModel);
        Theme.styleTable(tblUsers);

        p.add(form, BorderLayout.NORTH);
        p.add(new JScrollPane(tblUsers), BorderLayout.CENTER);
        return p;
    }

    private JPanel buildHistoryTab() {
        JPanel p = new JPanel(new BorderLayout(0, 12));
        p.setBackground(Theme.BG);
        p.setBorder(BorderFactory.createEmptyBorder(12, 16, 16, 16));

        JPanel bar = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        bar.setBackground(Theme.BG);
        JButton btnReload = Theme.secondaryButton("Tải lịch sử");
        btnReload.setIcon(VectorIcons.refresh(Theme.TEXT_SECONDARY));
        btnReload.addActionListener(e -> reloadHistory());
        bar.add(btnReload);

        logModel = new DefaultTableModel(
                new String[]{"Thời gian", "Tài khoản", "Hành động", "Đường dẫn tệp", "Đã truyền", "Resume từ", "Trạng thái", "SHA-256"}, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        JTable tblLogs = new JTable(logModel);
        Theme.styleTable(tblLogs);

        p.add(bar, BorderLayout.NORTH);
        p.add(new JScrollPane(tblLogs), BorderLayout.CENTER);
        return p;
    }

    private void loadConfigAndStore() {
        try {
            AppConfig cfg = AppConfig.loadDefault();
            txtPort.setText(String.valueOf(cfg.getServerPort()));
            txtRootDir.setText(cfg.getRootDir().toString());
            pasvMinPort = cfg.getPasvMinPort();
            pasvMaxPort = cfg.getPasvMaxPort();
            if (cfg.hasSupabaseConfig()) {
                dataStore = CachedDataStore.open(cfg.getSupabaseUrl(), cfg.getSupabaseKey());
            } else {
                dataStore = new InMemoryDataStore();
            }
        } catch (IOException e) {
            dataStore = new InMemoryDataStore();
            appendLog("Cảnh báo: lỗi đọc config.properties, chuyển sang bộ nhớ cục bộ (" + e.getMessage() + ")");
        }
        checkDbConnection();
    }

    private void checkDbConnection() {
        new SwingWorker<Boolean, Void>() {
            @Override
            protected Boolean doInBackground() {
                return dataStore.ping();
            }

            @Override
            protected void done() {
                try {
                    boolean ok = get();
                    if (!(dataStore instanceof InMemoryDataStore)) {
                        lblDbStatus.setText(ok ? "Supabase: Đã kết nối" : "Supabase: Mất mạng, dùng dữ liệu lưu tạm");
                        lblDbStatus.setIcon(VectorIcons.statusDot(ok ? Theme.GREEN : Theme.AMBER));
                        if (!ok) {
                            appendLog("Cảnh báo: không kết nối được Supabase, Server dùng dữ liệu lưu tạm và gửi bù khi có mạng");
                        }
                    } else {
                        lblDbStatus.setText("DB: Cục bộ (chưa gắn Supabase)");
                        lblDbStatus.setIcon(VectorIcons.statusDot(Theme.AMBER));
                    }
                    reloadUsers();
                    reloadHistory();
                } catch (Exception ignored) {
                }
            }
        }.execute();
    }

    private void chooseRootDir() {
        JFileChooser fc = new JFileChooser(txtRootDir.getText());
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            txtRootDir.setText(fc.getSelectedFile().getAbsolutePath());
        }
    }

    private void toggleServer() {
        if (ftpServer != null && ftpServer.isRunning()) {
            ftpServer.stop();
            btnStartStop.setText("Khởi động Server");
            lblServerStatus.setText("Server đang dừng");
            lblServerStatus.setIcon(VectorIcons.statusDot(Theme.TEXT_MUTED));
            txtPort.setEnabled(true);
            txtRootDir.setEnabled(true);
            return;
        }
        int port;
        try {
            port = Integer.parseInt(txtPort.getText().trim());
        } catch (NumberFormatException e) {
            JOptionPane.showMessageDialog(this, "Cổng phải là số nguyên từ 1 đến 65535", "Lỗi cấu hình", JOptionPane.ERROR_MESSAGE);
            return;
        }
        try {
            FileStorage storage = new FileStorage(Path.of(txtRootDir.getText().trim()));
            ftpServer = new FtpServer(port, pasvMinPort, pasvMaxPort, storage, dataStore, this);
            ftpServer.start();
            String lanIp = NetworkUtil.primaryLanIpv4();
            btnStartStop.setText("Dừng Server");
            lblServerStatus.setText("IP LAN: " + lanIp + ":" + ftpServer.getPort() + " (PASV " + pasvMinPort + "-" + pasvMaxPort + ")");
            lblServerStatus.setIcon(VectorIcons.statusDot(Theme.GREEN));
            txtPort.setEnabled(false);
            txtRootDir.setEnabled(false);
            appendLog(NetworkUtil.connectHint(NetworkUtil.getLocalLanIpv4Addresses(),
                    " cổng " + ftpServer.getPort() + " (PASV " + pasvMinPort + "-" + pasvMaxPort + ")"));
        } catch (IOException e) {
            JOptionPane.showMessageDialog(this, "Không khởi động được Server: " + e.getMessage(), "Lỗi mạng", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void createStudentAccount() {
        String uname = txtNewUser.getText().trim();
        String pass = new String(txtNewPass.getPassword());
        if (!UserRecord.isValidUsername(uname) || pass.length() < 4) {
            JOptionPane.showMessageDialog(this, "Tên đăng nhập chỉ gồm chữ thường không dấu, số, dấu _ (tối đa 32 ký tự) và mật khẩu tối thiểu 4 ký tự", "Dữ liệu chưa hợp lệ", JOptionPane.WARNING_MESSAGE);
            return;
        }
        new SwingWorker<Void, Void>() {
            private String err;

            @Override
            protected Void doInBackground() {
                try {
                    UserRecord u = new UserRecord(uname, HashUtil.hashPassword(pass), "student", "home/" + uname, true);
                    dataStore.createUser(u);
                } catch (IOException ex) {
                    err = ex.getMessage();
                }
                return null;
            }

            @Override
            protected void done() {
                if (err != null) {
                    JOptionPane.showMessageDialog(ServerFrame.this, "Không tạo được tài khoản: " + err, "Lỗi lưu trữ", JOptionPane.ERROR_MESSAGE);
                } else {
                    txtNewUser.setText("");
                    txtNewPass.setText("");
                    appendLog("Admin đã tạo tài khoản sinh viên: " + uname);
                    reloadUsers();
                }
            }
        }.execute();
    }

    private void toggleSelectedUserLock() {
        int row = tblUsers.getSelectedRow();
        if (row < 0) {
            return;
        }
        String uname = String.valueOf(userModel.getValueAt(row, 0));
        String role = String.valueOf(userModel.getValueAt(row, 1));
        if ("admin".equalsIgnoreCase(role)) {
            JOptionPane.showMessageDialog(this, "Không khóa tài khoản quản trị", "Thông báo", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        boolean currentlyActive = "Hoạt động".equals(userModel.getValueAt(row, 3));
        new SwingWorker<Void, Void>() {
            @Override
            protected Void doInBackground() throws Exception {
                dataStore.setUserActive(uname, !currentlyActive);
                if (currentlyActive && ftpServer != null) {
                    ftpServer.disconnectUser(uname);
                }
                return null;
            }

            @Override
            protected void done() {
                try {
                    get();
                    appendLog("Đã cập nhật trạng thái tài khoản " + uname + ": " + (!currentlyActive ? "Mở khóa" : "Khóa"));
                } catch (Exception e) {
                    appendLog("Không đổi được trạng thái tài khoản " + uname + ": " + e.getMessage());
                }
                reloadUsers();
            }
        }.execute();
    }

    /** Hộp đánh dấu: tài khoản đang chọn được tải tệp của những ai. Yêu cầu đang chờ mà bỏ trống là từ chối. */
    private void editSelectedUserPermission() {
        int row = tblUsers.getSelectedRow();
        if (row < 0 || "admin".equalsIgnoreCase(String.valueOf(userModel.getValueAt(row, 1)))) {
            JOptionPane.showMessageDialog(this, "Chọn một tài khoản sinh viên trong bảng trước. Quản trị viên đã tải được mọi tệp.",
                    "Cấp quyền tải", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        String grantee = String.valueOf(userModel.getValueAt(row, 0));
        JPanel box = new JPanel(new GridLayout(0, 1, 0, 4));
        box.add(new JLabel(grantee + " được tải tệp trong shared của:"));
        List<JCheckBox> checks = new ArrayList<>();
        for (int i = 0; i < userModel.getRowCount(); i++) {
            String owner = String.valueOf(userModel.getValueAt(i, 0));
            if (owner.equals(grantee) || "admin".equalsIgnoreCase(String.valueOf(userModel.getValueAt(i, 1)))) {
                continue;
            }
            JCheckBox check = new JCheckBox(owner + (has(PermissionRecord::granted, grantee, owner) || !has(p -> true, grantee, owner)
                    ? "" : " (đang xin, bỏ trống là từ chối)"), has(PermissionRecord::granted, grantee, owner));
            check.setName(owner);
            checks.add(check);
            box.add(check);
        }
        if (JOptionPane.showConfirmDialog(this, new JScrollPane(box), "Cấp quyền tải cho " + grantee,
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) {
            return;
        }
        List<JCheckBox> changed = checks.stream().filter(c -> c.isSelected()
                ? !has(PermissionRecord::granted, grantee, c.getName()) : has(p -> true, grantee, c.getName())).toList();
        new SwingWorker<Void, Void>() {
            @Override
            protected Void doInBackground() throws Exception {
                for (JCheckBox c : changed) {
                    dataStore.setPermission(grantee, c.getName(), c.isSelected());
                    appendLog((c.isSelected() ? "Admin cho " : "Admin không cho ") + grantee + " tải tệp của " + c.getName());
                }
                return null;
            }

            @Override
            protected void done() {
                try {
                    get();
                } catch (Exception e) {
                    appendLog("Không lưu được quyền tải của " + grantee + ": " + e.getMessage());
                }
                reloadUsers();
            }
        }.execute();
    }

    private boolean has(Predicate<PermissionRecord> kind, String grantee, String owner) {
        return permissions.stream().anyMatch(p -> p.grantee().equals(grantee) && p.owner().equals(owner) && kind.test(p));
    }

    private String owners(String grantee, boolean granted) {
        return permissions.stream().filter(p -> p.grantee().equals(grantee) && p.granted() == granted)
                .map(PermissionRecord::owner).collect(Collectors.joining(", "));
    }

    @Override
    public void onPermissionRequested() {
        SwingUtilities.invokeLater(this::reloadUsers);
    }

    private void reloadUsers() {
        new SwingWorker<List<UserRecord>, Void>() {
            private List<PermissionRecord> found = List.of();

            @Override
            protected List<UserRecord> doInBackground() throws Exception {
                try {
                    found = dataStore.listPermissions();
                } catch (IOException e) {
                    appendLog("Không đọc được quyền tải: " + e.getMessage());
                }
                return dataStore.listUsers();
            }

            @Override
            protected void done() {
                try {
                    List<UserRecord> list = get();
                    permissions = found;
                    userModel.setRowCount(0);
                    for (UserRecord u : list) {
                        userModel.addRow(new Object[]{
                            u.username(), u.role(), u.homeSubdir(), u.active() ? "Hoạt động" : "Đã khóa",
                            u.isAdmin() ? "Mọi tài khoản" : owners(u.username(), true), owners(u.username(), false)
                        });
                    }
                } catch (Exception e) {
                    appendLog("Lỗi tải danh sách tài khoản: " + e.getMessage());
                }
            }
        }.execute();
    }

    private void reloadHistory() {
        new SwingWorker<List<TransferLogRecord>, Void>() {
            @Override
            protected List<TransferLogRecord> doInBackground() throws Exception {
                return dataStore.listTransferLogs(100);
            }

            @Override
            protected void done() {
                try {
                    List<TransferLogRecord> logs = get();
                    logModel.setRowCount(0);
                    for (TransferLogRecord l : logs) {
                        String okText = l.sha256Ok() == null ? "-" : (l.sha256Ok() ? "Khớp" : "Lệch");
                        logModel.addRow(new Object[]{
                            l.createdAt(),
                            l.username(),
                            l.action(),
                            l.filePath(),
                            FileItem.formatSize(l.bytesTransferred()) + " / " + FileItem.formatSize(l.totalBytes()),
                            FileItem.formatSize(l.resumedFrom()),
                            l.status(),
                            okText
                        });
                    }
                } catch (Exception e) {
                    appendLog("Lỗi tải lịch sử truyền: " + e.getMessage());
                }
            }
        }.execute();
    }

    private void appendLog(String line) {
        SwingUtilities.invokeLater(() -> {
            txtLog.append(line + "\n");
            txtLog.setCaretPosition(txtLog.getDocument().getLength());
        });
    }

    @Override
    public void onLog(String message) {
        appendLog(message);
    }

    @Override
    public void onSessionsChanged(List<ClientSessionInfo> sessions) {
        SwingUtilities.invokeLater(() -> {
            sessionModel.setRowCount(0);
            for (ClientSessionInfo s : sessions) {
                sessionModel.addRow(new Object[]{s.sessionId(), s.remoteIp(), s.username(), s.currentDir(), s.status()});
            }
        });
    }

    // Variables declaration - do not modify//GEN-BEGIN:variables
    private javax.swing.JPanel rootPanel;
    // End of variables declaration//GEN-END:variables
}
