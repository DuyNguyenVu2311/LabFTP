package doanmonhoc.ui;

import doanmonhoc.client.FtpClientCore;
import doanmonhoc.common.FileItem;
import doanmonhoc.common.HashUtil;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;

/**
 * Màn hình Mini-FTP Client hai khung (Local và Remote), hỗ trợ Pause/Resume và kiểm tra SHA-256.
 */
public class ClientFrame extends javax.swing.JFrame {
    private static final long LOCK_WAIT_MS = 35_000L;
    private final FtpClientCore client;
    private final String sessionTitle;

    private Path localDir = Path.of(System.getProperty("user.home")).toAbsolutePath().normalize();
    private String remoteDir = "/";
    private List<FileItem> localItems = new ArrayList<>();
    private List<FileItem> remoteItems = new ArrayList<>();

    private JTextField txtLocalPath;
    private JTextField txtRemotePath;
    private DefaultTableModel localModel;
    private DefaultTableModel remoteModel;
    private JTable tblLocal;
    private JTable tblRemote;

    private JLabel lblTransferFile;
    private JLabel lblTransferStats;
    private JProgressBar progressBar;
    private JLabel lblIntegrity;
    private JButton btnPause;
    private JButton btnResume;
    private JButton btnCancel;
    private JButton btnRefresh;
    private JButton btnHash;
    private JButton btnUpload;
    private JButton btnDownload;
    private JButton btnAsk;
    private JButton btnMkdir;
    private JButton btnDelete;
    private JButton btnRemoteUp;
    private JTextArea txtProtocolLog;

    private final AtomicBoolean pauseFlag = new AtomicBoolean(false);
    private final AtomicBoolean cancelFlag = new AtomicBoolean(false);
    private volatile boolean transferActive = false;
    private boolean lastWasUpload = true;
    private Path lastLocalFile;
    private String lastRemoteName;
    private String lastRemoteDir;
    // Thứ tự nút của hộp hỏi khi tệp đã có
    private static final int OVERWRITE = 0;
    private static final int KEEP_BOTH = 1;
    private static final FtpClientCore.TransferResult KEPT_OLD_FILE =
            new FtpClientCore.TransferResult(false, false, "", 0L, "Đã hủy, không truyền");

    public ClientFrame(FtpClientCore client, String host, int port, String username) {
        this.client = client;
        this.sessionTitle = username + " @ " + host + ":" + port;
        Theme.installLookAndFeel();
        initComponents();
        buildUi();
        if (this.client != null) {
            this.client.setProtocolLogger((dir, line) -> appendProtocolLog(dir + " " + line));
            refreshLocal();
            refreshRemote();
        } else {
            refreshLocal();
        }
        setLocationRelativeTo(null);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                closeSession();
            }
        });
    }

    /** Không gọi quit() trên luồng giao diện, vì phải chờ máy chủ trả lời. */
    private void closeSession() {
        if (client == null) {
            return;
        }
        if (transferActive) {
            client.disconnectNow();
        } else {
            new Thread(client::quit, "LabFTP-Quit").start();
        }
    }

    @SuppressWarnings("unchecked")
    // <editor-fold defaultstate="collapsed" desc="Generated Code">//GEN-BEGIN:initComponents
    private void initComponents() {

        rootPanel = new javax.swing.JPanel();

        setDefaultCloseOperation(javax.swing.WindowConstants.DISPOSE_ON_CLOSE);
        setTitle("LabFTP Client");

        rootPanel.setLayout(new java.awt.BorderLayout());
        getContentPane().add(rootPanel, java.awt.BorderLayout.CENTER);

        pack();
    }// </editor-fold>//GEN-END:initComponents

    private void buildUi() {
        rootPanel.setBackground(Theme.BG);
        rootPanel.setPreferredSize(new Dimension(1140, 720));

        // Thanh đầu cửa sổ
        JPanel topBar = new JPanel(new BorderLayout(12, 0));
        topBar.setBackground(Theme.SURFACE);
        topBar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.BORDER),
                BorderFactory.createEmptyBorder(10, 16, 10, 16)));

        JLabel lblSession = new JLabel(sessionTitle, VectorIcons.statusDot(Theme.GREEN), JLabel.LEFT);
        lblSession.setFont(Theme.FONT_UI_MEDIUM);
        lblSession.setForeground(Theme.TEXT_PRIMARY);
        lblSession.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 16));

        JPanel topActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        topActions.setBackground(Theme.SURFACE);

        btnRefresh = Theme.secondaryButton("Làm mới");
        btnRefresh.setIcon(VectorIcons.refresh(Theme.TEXT_SECONDARY));
        btnRefresh.addActionListener(e -> {
            refreshLocal();
            refreshRemote();
        });

        btnHash = Theme.secondaryButton("Kiểm tra SHA-256");
        btnHash.setIcon(VectorIcons.shieldCheck(Theme.TEXT_SECONDARY));
        btnHash.addActionListener(e -> verifySelectedRemoteHash());

        JButton btnDisconnect = Theme.dangerButton("Ngắt kết nối");
        btnDisconnect.addActionListener(e -> {
            closeSession();
            new LoginFrame().setVisible(true);
            dispose();
        });

        topActions.add(btnRefresh);
        topActions.add(btnHash);
        topActions.add(btnDisconnect);
        topBar.add(lblSession, BorderLayout.WEST);
        topBar.add(topActions, BorderLayout.EAST);

        // Hai khung Local và Remote
        JSplitPane splitPane = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, buildLocalPane(), buildRemotePane());
        splitPane.setResizeWeight(0.5);
        splitPane.setBorder(BorderFactory.createEmptyBorder());

        // Đáy: Thanh tiến độ + Nhật ký giao thức
        JPanel bottom = new JPanel();
        bottom.setLayout(new BoxLayout(bottom, BoxLayout.Y_AXIS));
        bottom.add(buildTransferPanel());
        bottom.add(buildLogPanel());

        rootPanel.add(topBar, BorderLayout.NORTH);
        rootPanel.add(splitPane, BorderLayout.CENTER);
        rootPanel.add(bottom, BorderLayout.SOUTH);
        pack();
    }

    private JPanel buildLocalPane() {
        JPanel p = new JPanel(new BorderLayout(0, 8));
        p.setBackground(Theme.SURFACE);
        p.setBorder(BorderFactory.createEmptyBorder(12, 16, 12, 12));

        JPanel head = new JPanel(new BorderLayout(8, 0));
        head.setBackground(Theme.SURFACE);
        head.add(Theme.sectionLabel("Máy cá nhân (Local)"), BorderLayout.WEST);
        JButton btnChoose = Theme.secondaryButton("Chọn thư mục");
        btnChoose.addActionListener(e -> chooseLocalDir());
        head.add(btnChoose, BorderLayout.EAST);

        JPanel pathBar = new JPanel(new BorderLayout(8, 0));
        pathBar.setBackground(Theme.SURFACE);
        JButton btnUp = Theme.secondaryButton("Lên");
        btnUp.addActionListener(e -> {
            Path parent = localDir.getParent();
            if (parent != null) {
                localDir = parent;
                refreshLocal();
            }
        });
        txtLocalPath = new JTextField(localDir.toString());
        txtLocalPath.setEditable(false);
        Theme.styleField(txtLocalPath, true);
        pathBar.add(btnUp, BorderLayout.WEST);
        pathBar.add(txtLocalPath, BorderLayout.CENTER);

        JPanel north = new JPanel();
        north.setLayout(new BoxLayout(north, BoxLayout.Y_AXIS));
        north.setBackground(Theme.SURFACE);
        north.add(head);
        north.add(Box.createVerticalStrut(8));
        north.add(pathBar);

        localModel = new DefaultTableModel(new String[]{"Tên tệp", "Loại", "Kích thước"}, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        tblLocal = new JTable(localModel);
        Theme.styleTable(tblLocal);
        tblLocal.getColumnModel().getColumn(0).setCellRenderer(new NameIconRenderer(true));
        tblLocal.getColumnModel().getColumn(2).setCellRenderer(rightMonoRenderer());
        tblLocal.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2) {
                    int row = tblLocal.getSelectedRow();
                    if (row >= 0 && row < localItems.size() && localItems.get(row).directory()) {
                        localDir = localDir.resolve(localItems.get(row).name()).normalize();
                        refreshLocal();
                    }
                }
            }
        });

        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        footer.setBackground(Theme.SURFACE);
        btnUpload = Theme.primaryButton("Tải lên");
        btnUpload.setIcon(VectorIcons.upload(java.awt.Color.WHITE));
        btnUpload.addActionListener(e -> startUpload(false));
        footer.add(btnUpload);

        p.add(north, BorderLayout.NORTH);
        p.add(new JScrollPane(tblLocal), BorderLayout.CENTER);
        p.add(footer, BorderLayout.SOUTH);
        return p;
    }

    private JPanel buildRemotePane() {
        JPanel p = new JPanel(new BorderLayout(0, 8));
        p.setBackground(Theme.SURFACE);
        p.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 16));

        JPanel head = new JPanel(new BorderLayout(8, 0));
        head.setBackground(Theme.SURFACE);
        head.add(Theme.sectionLabel("Máy chủ Lab (Remote)"), BorderLayout.WEST);

        JPanel headBtns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        headBtns.setBackground(Theme.SURFACE);
        btnMkdir = Theme.secondaryButton("Tạo thư mục");
        btnMkdir.addActionListener(e -> createRemoteDir());
        btnDelete = Theme.dangerButton("Xóa");
        btnDelete.addActionListener(e -> deleteSelectedRemote());
        headBtns.add(btnMkdir);
        headBtns.add(btnDelete);
        head.add(headBtns, BorderLayout.EAST);

        JPanel pathBar = new JPanel(new BorderLayout(8, 0));
        pathBar.setBackground(Theme.SURFACE);
        btnRemoteUp = Theme.secondaryButton("Lên");
        btnRemoteUp.addActionListener(e -> navigateRemote(".."));
        txtRemotePath = new JTextField(remoteDir);
        txtRemotePath.setEditable(false);
        Theme.styleField(txtRemotePath, true);
        pathBar.add(btnRemoteUp, BorderLayout.WEST);
        pathBar.add(txtRemotePath, BorderLayout.CENTER);

        JPanel north = new JPanel();
        north.setLayout(new BoxLayout(north, BoxLayout.Y_AXIS));
        north.setBackground(Theme.SURFACE);
        north.add(head);
        north.add(Box.createVerticalStrut(8));
        north.add(pathBar);

        remoteModel = new DefaultTableModel(new String[]{"Tên mục", "Kích thước", "SHA-256"}, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        tblRemote = new JTable(remoteModel);
        Theme.styleTable(tblRemote);
        tblRemote.getColumnModel().getColumn(0).setPreferredWidth(320); // đủ chỗ cho dòng "của sv01, chưa có quyền tải"
        tblRemote.getColumnModel().getColumn(0).setCellRenderer(new NameIconRenderer(false));
        tblRemote.getColumnModel().getColumn(1).setCellRenderer(rightMonoRenderer());
        tblRemote.getColumnModel().getColumn(2).setCellRenderer(leftMonoRenderer());
        tblRemote.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && !transferActive) {
                    int row = tblRemote.getSelectedRow();
                    if (row >= 0 && row < remoteItems.size() && remoteItems.get(row).directory()) {
                        navigateRemote(remoteItems.get(row).name());
                    }
                }
            }
        });

        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        footer.setBackground(Theme.SURFACE);
        btnDownload = Theme.primaryButton("Tải xuống");
        btnDownload.setIcon(VectorIcons.download(java.awt.Color.WHITE));
        btnDownload.addActionListener(e -> startDownload(false));
        btnAsk = Theme.secondaryButton("Xin quyền tải");
        btnAsk.addActionListener(e -> askSelectedPermission());
        footer.add(btnAsk);
        footer.add(btnDownload);

        p.add(north, BorderLayout.NORTH);
        p.add(new JScrollPane(tblRemote), BorderLayout.CENTER);
        p.add(footer, BorderLayout.SOUTH);
        return p;
    }

    private JPanel buildTransferPanel() {
        JPanel p = new JPanel(new BorderLayout(0, 8));
        p.setBackground(Theme.BG);
        p.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 1, 0, Theme.BORDER),
                BorderFactory.createEmptyBorder(12, 16, 12, 16)));

        JPanel topRow = new JPanel(new BorderLayout(12, 0));
        topRow.setBackground(Theme.BG);
        lblTransferFile = new JLabel("Chưa có phiên truyền tệp");
        lblTransferFile.setFont(Theme.FONT_UI_MEDIUM);
        lblTransferFile.setForeground(Theme.TEXT_PRIMARY);
        lblTransferStats = new JLabel("0 B / 0 B (0%)");
        lblTransferStats.setFont(Theme.FONT_UI);
        lblTransferStats.setForeground(Theme.TEXT_SECONDARY);
        lblTransferStats.setBorder(BorderFactory.createEmptyBorder(0, 12, 0, 4));
        topRow.add(lblTransferFile, BorderLayout.WEST);
        topRow.add(lblTransferStats, BorderLayout.EAST);

        progressBar = new JProgressBar(0, 100);
        progressBar.setPreferredSize(new Dimension(100, 10));
        progressBar.setForeground(Theme.PRIMARY);
        progressBar.setBackground(Theme.BORDER);
        progressBar.setBorderPainted(false);

        JPanel bottomRow = new JPanel(new BorderLayout(12, 0));
        bottomRow.setBackground(Theme.BG);
        lblIntegrity = new JLabel("Trạng thái SHA-256: Chờ truyền tệp", VectorIcons.statusDot(Theme.TEXT_MUTED), JLabel.LEFT);
        lblIntegrity.setFont(Theme.FONT_SMALL);
        lblIntegrity.setForeground(Theme.TEXT_SECONDARY);

        JPanel ctrlBtns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        ctrlBtns.setBackground(Theme.BG);
        btnPause = Theme.secondaryButton("Tạm dừng");
        btnPause.setEnabled(false);
        btnPause.addActionListener(e -> pauseFlag.set(true));

        btnResume = Theme.primaryButton("Tiếp tục");
        btnResume.setEnabled(false);
        btnResume.addActionListener(e -> {
            if (lastWasUpload) {
                startUpload(true);
            } else {
                startDownload(true);
            }
        });

        btnCancel = Theme.dangerButton("Hủy");
        btnCancel.setEnabled(false);
        btnCancel.addActionListener(e -> cancelFlag.set(true));

        ctrlBtns.add(btnPause);
        ctrlBtns.add(btnResume);
        ctrlBtns.add(btnCancel);

        bottomRow.add(lblIntegrity, BorderLayout.WEST);
        bottomRow.add(ctrlBtns, BorderLayout.EAST);

        p.add(topRow, BorderLayout.NORTH);
        p.add(progressBar, BorderLayout.CENTER);
        p.add(bottomRow, BorderLayout.SOUTH);
        return p;
    }

    private JScrollPane buildLogPanel() {
        txtProtocolLog = new JTextArea(4, 40);
        txtProtocolLog.setEditable(false);
        txtProtocolLog.setFont(Theme.FONT_MONO);
        txtProtocolLog.setBackground(Theme.LOG_BG);
        txtProtocolLog.setForeground(Theme.LOG_FG);
        txtProtocolLog.setBorder(BorderFactory.createEmptyBorder(8, 12, 8, 12));
        JScrollPane sp = new JScrollPane(txtProtocolLog);
        sp.setBorder(BorderFactory.createEmptyBorder());
        sp.setPreferredSize(new Dimension(100, 108));
        return sp;
    }

    private void chooseLocalDir() {
        JFileChooser fc = new JFileChooser(localDir.toFile());
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            localDir = fc.getSelectedFile().toPath().toAbsolutePath().normalize();
            refreshLocal();
        }
    }

    private void refreshLocal() {
        txtLocalPath.setText(localDir.toString());
        localItems.clear();
        localModel.setRowCount(0);
        if (!Files.isDirectory(localDir)) {
            return;
        }
        try (Stream<Path> s = Files.list(localDir)) {
            s.forEach(p -> {
                String name = p.getFileName().toString();
                if (name.endsWith(".part")) {
                    return;
                }
                boolean isDir = Files.isDirectory(p);
                long size = 0L;
                try {
                    size = isDir ? 0L : Files.size(p);
                } catch (IOException ignored) {
                }
                localItems.add(new FileItem(isDir, name, size, 0L, ""));
            });
        } catch (IOException ignored) {
        }
        localItems.sort(Comparator.comparing(FileItem::directory).reversed()
                .thenComparing(FileItem::name, String.CASE_INSENSITIVE_ORDER));
        for (FileItem item : localItems) {
            String ext = item.directory() ? "Thư mục" : extensionOf(item.name());
            localModel.addRow(new Object[]{item.name(), ext, item.directory() ? "-" : FileItem.formatSize(item.size())});
        }
    }

    private void refreshRemote() {
        if (client == null) {
            return;
        }
        new SwingWorker<List<FileItem>, Void>() {
            private String pwdVal;
            private String err;

            @Override
            protected List<FileItem> doInBackground() {
                try {
                    reconnectIfClosed();
                    pwdVal = client.pwd();
                    return client.list();
                } catch (IOException e) {
                    err = e.getMessage();
                    return null;
                }
            }

            @Override
            protected void done() {
                if (err != null) {
                    showError(err);
                    return;
                }
                try {
                    remoteDir = pwdVal;
                    txtRemotePath.setText(remoteDir);
                    remoteItems = get();
                    remoteModel.setRowCount(0);
                    for (FileItem item : remoteItems) {
                        remoteModel.addRow(new Object[]{
                            item.name(),
                            item.directory() ? "Thư mục" : FileItem.formatSize(item.size()),
                            item.directory() ? "-" : HashUtil.shortHash(item.sha256())
                        });
                    }
                } catch (Exception e) {
                    showError(e.getMessage());
                }
            }
        }.execute();
    }

    private void navigateRemote(String dir) {
        if (client == null) {
            return;
        }
        new SwingWorker<Void, Void>() {
            private String err;

            @Override
            protected Void doInBackground() {
                try {
                    reconnectIfClosed();
                    client.cwd(dir);
                } catch (IOException e) {
                    err = e.getMessage();
                }
                return null;
            }

            @Override
            protected void done() {
                if (err != null) {
                    showError(err);
                } else {
                    refreshRemote();
                }
            }
        }.execute();
    }

    private void createRemoteDir() {
        String name = JOptionPane.showInputDialog(this, "Nhập tên thư mục mới:");
        if (name == null || name.trim().isEmpty() || client == null) {
            return;
        }
        new SwingWorker<Void, Void>() {
            private String err;

            @Override
            protected Void doInBackground() {
                try {
                    reconnectIfClosed();
                    client.mkdir(name.trim());
                } catch (IOException e) {
                    err = e.getMessage();
                }
                return null;
            }

            @Override
            protected void done() {
                if (err != null) {
                    showError(err);
                } else {
                    refreshRemote();
                }
            }
        }.execute();
    }

    private void deleteSelectedRemote() {
        int row = tblRemote.getSelectedRow();
        if (row < 0 || row >= remoteItems.size() || client == null) {
            return;
        }
        FileItem item = remoteItems.get(row);
        if (item.directory()) {
            showError("Chỉ hỗ trợ xóa tệp");
            return;
        }
        int confirm = JOptionPane.showConfirmDialog(this, "Xác nhận xóa tệp " + item.name() + "?", "Xóa tệp", JOptionPane.YES_NO_OPTION);
        if (confirm != JOptionPane.YES_OPTION) {
            return;
        }
        new SwingWorker<Void, Void>() {
            private String err;

            @Override
            protected Void doInBackground() {
                try {
                    reconnectIfClosed();
                    client.delete(item.name());
                } catch (IOException e) {
                    err = e.getMessage();
                }
                return null;
            }

            @Override
            protected void done() {
                if (err != null) {
                    showError(err);
                } else {
                    refreshRemote();
                }
            }
        }.execute();
    }

    private void askSelectedPermission() {
        int row = tblRemote.getSelectedRow();
        if (row < 0 || row >= remoteItems.size() || client == null || !FileItem.LOCKED.equals(remoteItems.get(row).access())) {
            showError("Chọn một tệp có ghi \"chưa có quyền tải\" ở khung Máy chủ Lab");
            return;
        }
        String name = remoteItems.get(row).name();
        new SwingWorker<Void, Void>() {
            private String err;

            @Override
            protected Void doInBackground() {
                try {
                    reconnectIfClosed();
                    client.askPermission(name);
                } catch (IOException e) {
                    err = e.getMessage();
                }
                return null;
            }

            @Override
            protected void done() {
                if (err != null) {
                    showError(err);
                }
                refreshRemote();
            }
        }.execute();
    }

    private void verifySelectedRemoteHash() {
        int row = tblRemote.getSelectedRow();
        if (row < 0 || row >= remoteItems.size() || client == null) {
            return;
        }
        FileItem item = remoteItems.get(row);
        if (item.directory()) {
            return;
        }
        new SwingWorker<FtpClientCore.HashCheck, Void>() {
            private String err;

            @Override
            protected FtpClientCore.HashCheck doInBackground() {
                try {
                    reconnectIfClosed();
                    return client.hash(item.name());
                } catch (IOException e) {
                    err = e.getMessage();
                    return null;
                }
            }

            @Override
            protected void done() {
                if (err != null) {
                    showError(err);
                    return;
                }
                try {
                    FtpClientCore.HashCheck h = get();
                    if (h.stored() == null) {
                        lblIntegrity.setText("Chưa có SHA-256 gốc để so sánh (" + item.name() + "): " + h.actual());
                        lblIntegrity.setIcon(VectorIcons.statusDot(Theme.AMBER));
                        lblIntegrity.setForeground(Theme.AMBER);
                    } else if (h.actual().equalsIgnoreCase(h.stored())) {
                        lblIntegrity.setText("Toàn vẹn, SHA-256 khớp (" + item.name() + "): " + h.actual());
                        lblIntegrity.setIcon(VectorIcons.statusDot(Theme.GREEN));
                        lblIntegrity.setForeground(Theme.GREEN_TEXT);
                    } else {
                        lblIntegrity.setText("TỆP ĐÃ BỊ THAY ĐỔI (" + item.name() + "): hiện tại "
                                + HashUtil.shortHash(h.actual()) + ", lúc tải lên " + HashUtil.shortHash(h.stored()));
                        lblIntegrity.setIcon(VectorIcons.statusDot(Theme.RED));
                        lblIntegrity.setForeground(Theme.RED);
                    }
                } catch (Exception e) {
                    showError(e.getMessage());
                }
            }
        }.execute();
    }

    private void startUpload(boolean resume) {
        if (client == null) {
            return;
        }
        Path fileToSend;
        String remoteName;
        if (resume && lastLocalFile != null && lastRemoteName != null) {
            fileToSend = lastLocalFile;
            remoteName = lastRemoteName;
        } else {
            int row = tblLocal.getSelectedRow();
            if (row < 0 || row >= localItems.size() || localItems.get(row).directory()) {
                showError("Chọn một tệp ở khung Máy cá nhân để tải lên");
                return;
            }
            remoteName = localItems.get(row).name();
            fileToSend = localDir.resolve(remoteName);
            lastLocalFile = fileToSend;
            lastRemoteName = remoteName;
            lastRemoteDir = remoteDir;
            lastWasUpload = true;
        }

        pauseFlag.set(false);
        cancelFlag.set(false);
        setTransferControls(true, false);
        lblTransferFile.setText((resume ? "Tiếp tục tải lên: " : "Tải lên: ") + remoteName);
        lblIntegrity.setText("Đang truyền và tính SHA-256...");
        lblIntegrity.setIcon(VectorIcons.statusDot(Theme.PRIMARY));
        lblIntegrity.setForeground(Theme.TEXT_SECONDARY);

        new SwingWorker<FtpClientCore.TransferResult, Void>() {
            private String err;

            @Override
            protected FtpClientCore.TransferResult doInBackground() {
                try {
                    prepareConnection(resume);
                    long[] info = resume ? new long[2] : client.partInfo(remoteName);
                    boolean continuePart = resume || askContinue(info[0], Files.size(fileToSend));
                    int answer = resume ? OVERWRITE : askOverwrite("Trên máy chủ", remoteName, info[1]);
                    if (answer == KEEP_BOTH) {
                        Set<String> there = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
                        client.list().forEach(i -> there.add(i.name()));
                        String free = FileItem.freeName(remoteName, false, there::contains);
                        lastRemoteName = free; // để nút Tiếp tục truyền đúng tệp mới
                        return uploadWaitingForLock(fileToSend, free, false);
                    }
                    return answer == OVERWRITE ? uploadWaitingForLock(fileToSend, remoteName, continuePart) : KEPT_OLD_FILE;
                } catch (IOException e) {
                    err = e.getMessage();
                    return null;
                }
            }

            @Override
            protected void done() {
                handleTransferFinished(this, err);
                if (err == null) {
                    refreshRemote();
                }
            }
        }.execute();
    }

    private void startDownload(boolean resume) {
        if (client == null) {
            return;
        }
        Path localTarget;
        String remoteName;
        long remoteSize;
        if (resume && lastLocalFile != null && lastRemoteName != null) {
            localTarget = lastLocalFile;
            remoteName = lastRemoteName;
            remoteSize = 0L;
        } else {
            int row = tblRemote.getSelectedRow();
            if (row < 0 || row >= remoteItems.size() || remoteItems.get(row).directory()) {
                showError("Chọn một tệp ở khung Máy chủ Lab để tải xuống");
                return;
            }
            remoteName = remoteItems.get(row).name();
            remoteSize = remoteItems.get(row).size();
            localTarget = localDir.resolve(remoteName);
            lastLocalFile = localTarget;
            lastRemoteName = remoteName;
            lastRemoteDir = remoteDir;
            lastWasUpload = false;
        }

        pauseFlag.set(false);
        cancelFlag.set(false);
        setTransferControls(true, false);
        lblTransferFile.setText((resume ? "Tiếp tục tải xuống: " : "Tải xuống: ") + remoteName);
        lblIntegrity.setText("Đang tải xuống...");
        lblIntegrity.setIcon(VectorIcons.statusDot(Theme.PRIMARY));
        lblIntegrity.setForeground(Theme.TEXT_SECONDARY);

        new SwingWorker<FtpClientCore.TransferResult, Void>() {
            private String err;

            @Override
            protected FtpClientCore.TransferResult doInBackground() {
                try {
                    prepareConnection(resume);
                    Path part = localTarget.resolveSibling(localTarget.getFileName() + ".part");
                    boolean continuePart = resume
                            || askContinue(Files.isRegularFile(part) ? Files.size(part) : 0L, remoteSize);
                    int answer = resume ? OVERWRITE : askOverwrite("Trên máy này", remoteName,
                            Files.isRegularFile(localTarget) ? Files.size(localTarget) : 0L);
                    if (answer != OVERWRITE && answer != KEEP_BOTH) {
                        return KEPT_OLD_FILE;
                    }
                    Path target = answer == OVERWRITE ? localTarget : localTarget.resolveSibling(
                            FileItem.freeName(remoteName, false, n -> Files.exists(localTarget.resolveSibling(n))));
                    lastLocalFile = target; // để nút Tiếp tục truyền đúng tệp mới
                    return client.download(remoteName, target, continuePart && answer == OVERWRITE, pauseFlag, cancelFlag,
                            (recv, total, bps, from) -> updateProgressUi(recv, total, bps, from));
                } catch (IOException e) {
                    err = e.getMessage();
                    return null;
                }
            }

            @Override
            protected void done() {
                handleTransferFinished(this, err);
                refreshLocal();
            }
        }.execute();
    }

    /** Lần truyền trước bị lỗi thì đường lệnh đã đóng; nối lại rồi mới gửi lệnh. */
    private void reconnectIfClosed() throws IOException {
        if (!client.isConnected()) {
            client.ensureConnected();
        }
    }

    /** Kết nối lại nếu phiên đã đứt, rồi về đúng thư mục của tệp đang truyền dở. */
    private void prepareConnection(boolean resume) throws IOException {
        client.ensureConnected();
        if (resume && lastRemoteDir != null && !lastRemoteDir.equals(remoteDir)) {
            client.cwd(lastRemoteDir);
        }
    }

    /** Gọi từ luồng nền: hỏi có truyền tiếp phần .part còn lại của lần trước không. */
    private boolean askContinue(long partBytes, long totalBytes) throws IOException {
        if (partBytes <= 0 || partBytes >= totalBytes) {
            return false;
        }
        return ask("Tiếp tục truyền tệp", "Lần truyền trước dừng ở " + FileItem.formatSize(partBytes) + " / "
                + FileItem.formatSize(totalBytes) + ".\nTruyền tiếp từ đó? (Chọn No để truyền lại từ đầu)") != JOptionPane.NO_OPTION;
    }

    /** Gọi từ luồng nền: tệp đã có thì hỏi. Trả về OVERWRITE, KEEP_BOTH, hoặc số khác khi người dùng hủy. */
    private int askOverwrite(String where, String name, long oldSize) throws IOException {
        return oldSize <= 0 ? OVERWRITE : ask("Tệp đã có", where + " đã có tệp " + name + " (" + FileItem.formatSize(oldSize)
                + ").\nGiữ cả hai sẽ lưu tệp mới với tên khác.", "Ghi đè", "Giữ cả hai", "Hủy");
    }

    /** Trả về thứ tự của nút được bấm; không có options thì là hộp Yes, No. */
    private int ask(String title, String question, Object... options) throws IOException {
        int[] answer = new int[1];
        try {
            SwingUtilities.invokeAndWait(() -> answer[0] = JOptionPane.showOptionDialog(this, question, title, JOptionPane.YES_NO_OPTION,
                    JOptionPane.QUESTION_MESSAGE, null, options.length == 0 ? null : options, null));
        } catch (InterruptedException | InvocationTargetException e) {
            throw new IOException("Không hiển thị được hộp thoại", e);
        }
        return answer[0];
    }

    /** Khi rớt mạng, máy chủ giữ khóa tệp của phiên cũ tới 30 giây; chờ khóa nhả thay vì báo lỗi ngay. */
    private FtpClientCore.TransferResult uploadWaitingForLock(Path file, String remoteName, boolean resume) throws IOException {
        long deadline = System.currentTimeMillis() + LOCK_WAIT_MS;
        while (true) {
            try {
                return client.upload(file, remoteName, resume, pauseFlag, cancelFlag, this::updateProgressUi);
            } catch (IOException e) {
                boolean busy = e.getMessage() != null && e.getMessage().startsWith("450");
                if (!resume || !busy || cancelFlag.get() || System.currentTimeMillis() > deadline) {
                    throw e;
                }
                SwingUtilities.invokeLater(() -> lblIntegrity.setText("Máy chủ đang giải phóng phiên cũ, chờ tối đa 35 giây..."));
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    private void handleTransferFinished(SwingWorker<FtpClientCore.TransferResult, Void> worker, String err) {
        if (err != null) {
            setTransferControls(false, true);
            lblIntegrity.setText("Lỗi truyền tệp: " + err);
            lblIntegrity.setIcon(VectorIcons.statusDot(Theme.RED));
            lblIntegrity.setForeground(Theme.RED);
            return;
        }
        try {
            FtpClientCore.TransferResult res = worker.get();
            if (res == null) {
                setTransferControls(false, false);
                return;
            }
            if (res.completed()) {
                progressBar.setValue(100);
                setTransferControls(false, false);
                lblIntegrity.setText((cancelFlag.get() ? "Đã truyền xong trước khi kịp hủy. " : "")
                        + "Toàn vẹn: SHA-256 khớp (" + HashUtil.shortHash(res.sha256()) + ")");
                lblIntegrity.setIcon(VectorIcons.statusDot(Theme.GREEN));
                lblIntegrity.setForeground(Theme.GREEN_TEXT);
            } else if (res.paused()) {
                setTransferControls(false, true);
                lblIntegrity.setText(res.transferredBytes() == 0 ? "Tạm dừng khi chưa gửi byte nào"
                        : "Tạm dừng tại byte " + res.transferredBytes() + " (đã lưu .part)");
                lblIntegrity.setIcon(VectorIcons.statusDot(Theme.AMBER));
                lblIntegrity.setForeground(Theme.AMBER);
            } else {
                setTransferControls(false, false);
                lblIntegrity.setText(res.serverMessage());
                lblIntegrity.setIcon(VectorIcons.statusDot(Theme.TEXT_MUTED));
                lblIntegrity.setForeground(Theme.TEXT_MUTED);
            }
        } catch (Exception e) {
            setTransferControls(false, true);
            lblIntegrity.setText("Lỗi: " + e.getMessage());
            lblIntegrity.setIcon(VectorIcons.statusDot(Theme.RED));
            lblIntegrity.setForeground(Theme.RED);
        }
    }

    private void updateProgressUi(long done, long total, long bps, long from) {
        SwingUtilities.invokeLater(() -> {
            int pct = total <= 0 ? 100 : (int) Math.min(100, (done * 100L) / total);
            progressBar.setValue(pct);
            String speed = FileItem.formatSize(bps) + "/s";
            String resumeInfo = from > 0 ? " | REST " + from : "";
            lblTransferStats.setText(FileItem.formatSize(done) + " / " + FileItem.formatSize(total)
                    + " (" + pct + "%) | " + speed + resumeInfo);
        });
    }

    private void setTransferControls(boolean running, boolean canResume) {
        transferActive = running;
        btnPause.setEnabled(running);
        btnCancel.setEnabled(running);
        btnResume.setEnabled(!running && canResume);
        btnUpload.setEnabled(!running);
        btnDownload.setEnabled(!running);
        btnAsk.setEnabled(!running);
        btnMkdir.setEnabled(!running);
        btnDelete.setEnabled(!running);
        btnRefresh.setEnabled(!running);
        btnHash.setEnabled(!running);
        btnRemoteUp.setEnabled(!running);
    }

    private void appendProtocolLog(String line) {
        SwingUtilities.invokeLater(() -> {
            txtProtocolLog.append(line + "\n");
            txtProtocolLog.setCaretPosition(txtProtocolLog.getDocument().getLength());
        });
    }

    private void showError(String msg) {
        JOptionPane.showMessageDialog(this, msg, "Thông báo lỗi", JOptionPane.ERROR_MESSAGE);
    }

    private static String extensionOf(String name) {
        int idx = name.lastIndexOf('.');
        return idx > 0 && idx < name.length() - 1 ? name.substring(idx + 1).toUpperCase() : "FILE";
    }

    private static DefaultTableCellRenderer rightMonoRenderer() {
        DefaultTableCellRenderer r = new DefaultTableCellRenderer();
        r.setHorizontalAlignment(SwingConstants.RIGHT);
        r.setFont(Theme.FONT_MONO);
        return r;
    }

    private static DefaultTableCellRenderer leftMonoRenderer() {
        DefaultTableCellRenderer r = new DefaultTableCellRenderer();
        r.setFont(Theme.FONT_MONO);
        return r;
    }

    private final class NameIconRenderer extends DefaultTableCellRenderer {
        private final boolean isLocal;

        NameIconRenderer(boolean isLocal) {
            this.isLocal = isLocal;
        }

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean focus, int row, int col) {
            JLabel lbl = (JLabel) super.getTableCellRendererComponent(table, value, selected, focus, row, col);
            List<FileItem> source = isLocal ? localItems : remoteItems;
            if (row >= 0 && row < source.size()) {
                boolean isDir = source.get(row).directory();
                lbl.setIcon(isDir ? VectorIcons.folder(Theme.PRIMARY) : VectorIcons.file(Theme.TEXT_MUTED));
                lbl.setIconTextGap(8);
                if (!source.get(row).access().isEmpty()) {
                    lbl.setText(value + "  (của " + source.get(row).owner()
                            + (FileItem.WAITING.equals(source.get(row).access()) ? ", chờ admin duyệt)" : ", chưa có quyền tải)"));
                }
            }
            return lbl;
        }
    }

    // Variables declaration - do not modify//GEN-BEGIN:variables
    private javax.swing.JPanel rootPanel;
    // End of variables declaration//GEN-END:variables
}
