package doanmonhoc.ui;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import javax.swing.Icon;

/**
 * Bộ icon vector 16x16 nét 1.5px vẽ bằng Graphics2D (không dùng emoji).
 */
public final class VectorIcons {
    private VectorIcons() {
    }

    public static Icon statusDot(Color color) {
        return new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(color);
                g2.fillOval(x + 2, y + 3, 8, 8);
                g2.dispose();
            }

            @Override
            public int getIconWidth() {
                return 12;
            }

            @Override
            public int getIconHeight() {
                return 14;
            }
        };
    }

    public static Icon folder(Color color) {
        return new LineIcon(color, (g2, x, y) -> {
            g2.drawRoundRect(x + 1, y + 4, 14, 10, 2, 2);
            g2.drawLine(x + 1, y + 5, x + 6, y + 5);
            g2.drawLine(x + 6, y + 5, x + 8, y + 3);
            g2.drawLine(x + 2, y + 3, x + 6, y + 3);
        });
    }

    public static Icon file(Color color) {
        return new LineIcon(color, (g2, x, y) -> {
            g2.drawRoundRect(x + 3, y + 1, 10, 14, 2, 2);
            g2.drawLine(x + 6, y + 6, x + 10, y + 6);
            g2.drawLine(x + 6, y + 9, x + 10, y + 9);
            g2.drawLine(x + 6, y + 12, x + 9, y + 12);
        });
    }

    public static Icon upload(Color color) {
        return new LineIcon(color, (g2, x, y) -> {
            g2.drawLine(x + 8, y + 12, x + 8, y + 3);
            g2.drawLine(x + 5, y + 6, x + 8, y + 3);
            g2.drawLine(x + 11, y + 6, x + 8, y + 3);
            g2.drawLine(x + 3, y + 14, x + 13, y + 14);
        });
    }

    public static Icon download(Color color) {
        return new LineIcon(color, (g2, x, y) -> {
            g2.drawLine(x + 8, y + 2, x + 8, y + 11);
            g2.drawLine(x + 5, y + 8, x + 8, y + 11);
            g2.drawLine(x + 11, y + 8, x + 8, y + 11);
            g2.drawLine(x + 3, y + 14, x + 13, y + 14);
        });
    }

    public static Icon shieldCheck(Color color) {
        return new LineIcon(color, (g2, x, y) -> {
            int[] xs = {x + 8, x + 14, x + 13, x + 8, x + 3, x + 2};
            int[] ys = {y + 1, y + 4, y + 10, y + 15, y + 10, y + 4};
            g2.drawPolygon(xs, ys, 6);
            g2.drawLine(x + 5, y + 8, x + 7, y + 10);
            g2.drawLine(x + 7, y + 10, x + 11, y + 6);
        });
    }

    public static Icon refresh(Color color) {
        return new LineIcon(color, (g2, x, y) -> {
            g2.drawArc(x + 2, y + 2, 12, 12, 35, 290);
            g2.drawLine(x + 12, y + 2, x + 14, y + 5);
            g2.drawLine(x + 14, y + 5, x + 10, y + 5);
        });
    }

    @FunctionalInterface
    private interface Painter {
        void paint(Graphics2D g2, int x, int y);
    }

    private static final class LineIcon implements Icon {
        private final Color color;
        private final Painter painter;

        LineIcon(Color color, Painter painter) {
            this.color = color;
            this.painter = painter;
        }

        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(color);
            g2.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            painter.paint(g2, x, y);
            g2.dispose();
        }

        @Override
        public int getIconWidth() {
            return 16;
        }

        @Override
        public int getIconHeight() {
            return 16;
        }
    }
}
