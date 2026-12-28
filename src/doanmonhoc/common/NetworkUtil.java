package doanmonhoc.common;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;

/**
 * Lấy danh sách địa chỉ IPv4 LAN đang hoạt động để hiển thị trên ServerFrame khi demo nhiều máy.
 */
public final class NetworkUtil {
    private NetworkUtil() {
    }

    public static List<String> getLocalLanIpv4Addresses() {
        List<String> result = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (!nif.isUp() || nif.isLoopback() || nif.isVirtual()) {
                    continue;
                }
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress() && !addr.isLinkLocalAddress()) {
                        result.add(addr.getHostAddress());
                    }
                }
            }
        } catch (SocketException ignored) {
        }
        // Đưa IP của card mạng đang có tuyến ra ngoài lên đầu, tránh hiện nhầm card ảo VMware
        String routed = routedIpv4();
        if (result.remove(routed)) {
            result.add(0, routed);
        }
        if (result.isEmpty()) {
            result.add("127.0.0.1");
        }
        return result;
    }

    /** Địa chỉ VPN Tailscale (dải 100.64.0.0/10), dùng khi máy khách ở mạng khác và vào qua Internet. */
    public static boolean isVpnAddress(String ip) {
        String[] p = ip.split("\\.");
        return p.length == 4 && "100".equals(p[0]) && Integer.parseInt(p[1]) >= 64 && Integer.parseInt(p[1]) <= 127;
    }

    /** Dòng nhật ký cho biết máy khách nối tới đâu, kèm địa chỉ VPN nếu máy này có bật. */
    public static String connectHint(List<String> ips, String portText) {
        List<String> vpn = ips.stream().filter(NetworkUtil::isVpnAddress).toList();
        List<String> lan = ips.stream().filter(ip -> !isVpnAddress(ip)).toList();
        return "Máy khách trong mạng LAN kết nối tới: " + String.join(", ", lan) + portText
                + (vpn.isEmpty() ? "" : ". Máy ở mạng khác, qua Internet (VPN), kết nối tới: " + String.join(", ", vpn));
    }

    /** connect() trên UDP chỉ hỏi bảng định tuyến của hệ điều hành, không gửi gói tin nào. */
    private static String routedIpv4() {
        try (DatagramSocket s = new DatagramSocket()) {
            s.connect(new InetSocketAddress("8.8.8.8", 53));
            return s.getLocalAddress().getHostAddress();
        } catch (IOException | UncheckedIOException e) {
            return "";
        }
    }

    public static String primaryLanIpv4() {
        return getLocalLanIpv4Addresses().get(0);
    }
}
