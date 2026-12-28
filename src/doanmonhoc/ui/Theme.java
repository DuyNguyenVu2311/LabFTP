package doanmonhoc.ui;

import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.UIManager;
import javax.swing.border.Border;
import javax.swing.plaf.basic.BasicButtonUI;
import javax.swing.table.JTableHeader;

/**
 * Bảng màu, phông chữ và khoảng cách (lưới 4px) theo thiết kế LabFTP (ui-ux-pro-max + unslop).
 */
public final class Theme {
    public static final Color BG = new Color(0xF8, 0xFA, 0xFC);
    public static final Color SURFACE = Color.WHITE;
    public static final Color SURFACE_SUBTLE = new Color(0xF1, 0xF5, 0xF9);
    public static final Color BORDER = new Color(0xE2, 0xE8, 0xF0);
    public static final Color TEXT_PRIMARY = new Color(0x0F, 0x17, 0x2A);
    public static final Color TEXT_SECONDARY = new Color(0x47, 0x55, 0x69);
    public static final Color TEXT_MUTED = new Color(0x64, 0x74, 0x8B);

    public static final Color PRIMARY = new Color(0x25, 0x63, 0xEB);
    public static final Color PRIMARY_LIGHT = new Color(0xEF, 0xF6, 0xFF);
    public static final Color AMBER = new Color(0xD9, 0x77, 0x06);
    public static final Color AMBER_BG = new Color(0xFE, 0xF3, 0xC7);
    public static final Color GREEN = new Color(0x16, 0xA3, 0x4A);
    public static final Color GREEN_BG = new Color(0xDC, 0xFC, 0xE7);
    public static final Color GREEN_TEXT = new Color(0x16, 0x65, 0x34);
    public static final Color RED = new Color(0xDC, 0x26, 0x26);
    public static final Color RED_BG = new Color(0xFE, 0xE2, 0xE2);
    public static final Color LOG_BG = new Color(0x0F, 0x17, 0x2A);
    public static final Color LOG_FG = new Color(0xE2, 0xE8, 0xF0);

    public static final Font FONT_UI = new Font("Segoe UI", Font.PLAIN, 13);
    public static final Font FONT_UI_MEDIUM = new Font("Segoe UI", Font.BOLD, 13);
    public static final Font FONT_TITLE = new Font("Segoe UI", Font.BOLD, 15);
    public static final Font FONT_SECTION = new Font("Segoe UI", Font.BOLD, 14);
    public static final Font FONT_SMALL = new Font("Segoe UI", Font.PLAIN, 12);
    public static final Font FONT_MONO = new Font("Consolas", Font.PLAIN, 12);

    private Theme() {
    }

    public static void installLookAndFeel() {
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) {
        }
        UIManager.put("Panel.background", BG);
        UIManager.put("OptionPane.messageFont", FONT_UI);
        UIManager.put("OptionPane.buttonFont", FONT_UI);
    }

    public static Border cardBorder(int pad) {
        return BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER, 1),
                BorderFactory.createEmptyBorder(pad, pad, pad, pad));
    }

    public static JButton secondaryButton(String text) {
        JButton b = new JButton(text);
        b.setUI(new BasicButtonUI());
        b.setFont(FONT_UI);
        b.setForeground(TEXT_PRIMARY);
        b.setBackground(SURFACE);
        b.setFocusPainted(false);
        b.setOpaque(true);
        b.setContentAreaFilled(true);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER, 1),
                BorderFactory.createEmptyBorder(6, 12, 6, 12)));
        return b;
    }

    public static JButton primaryButton(String text) {
        JButton b = new JButton(text);
        b.setUI(new BasicButtonUI());
        b.setFont(FONT_UI_MEDIUM);
        b.setForeground(Color.WHITE);
        b.setBackground(PRIMARY);
        b.setFocusPainted(false);
        b.setOpaque(true);
        b.setContentAreaFilled(true);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(PRIMARY, 1),
                BorderFactory.createEmptyBorder(6, 14, 6, 14)));
        return b;
    }

    public static JButton dangerButton(String text) {
        JButton b = secondaryButton(text);
        b.setForeground(RED);
        b.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(0xFE, 0xCA, 0xCA), 1),
                BorderFactory.createEmptyBorder(6, 12, 6, 12)));
        return b;
    }

    public static void styleField(JTextField field, boolean mono) {
        field.setFont(mono ? FONT_MONO : FONT_UI);
        field.setForeground(TEXT_PRIMARY);
        field.setBackground(SURFACE);
        field.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER, 1),
                BorderFactory.createEmptyBorder(6, 8, 6, 8)));
        field.setPreferredSize(new Dimension(field.getPreferredSize().width, 32));
    }

    public static void styleTable(JTable table) {
        table.setFont(FONT_UI);
        table.setForeground(TEXT_PRIMARY);
        table.setBackground(SURFACE);
        table.setRowHeight(32);
        table.setShowVerticalLines(false);
        table.setGridColor(SURFACE_SUBTLE);
        table.setSelectionBackground(PRIMARY_LIGHT);
        table.setSelectionForeground(TEXT_PRIMARY);
        table.setFillsViewportHeight(true);

        JTableHeader header = table.getTableHeader();
        header.setFont(FONT_SMALL);
        header.setForeground(TEXT_MUTED);
        header.setBackground(BG);
        header.setReorderingAllowed(false);
        header.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, BORDER));
    }

    public static JLabel sectionLabel(String text) {
        JLabel l = new JLabel(text);
        l.setFont(FONT_SECTION);
        l.setForeground(TEXT_PRIMARY);
        return l;
    }
}
