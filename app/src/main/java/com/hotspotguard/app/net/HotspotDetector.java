package com.hotspotguard.app.net;

import android.content.Context;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiManager;

import java.lang.reflect.Method;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Detects whether Android's Wi-Fi Hotspot (SoftAP) is active and extracts
 * the active AP interface name, gateway IP, subnet prefix, prefix length, and SSID.
 *
 * Handles modern Android 11-16 randomized SoftAP subnets (e.g., 10.37.21.0/24 on Motorola/Pixel)
 * and bridged interface names such as ap_br_wlan2, wlan2, swlan0, softap0, ap0.
 */
public class HotspotDetector {
    private static final Set<String> AP_IFACE_HINTS = new HashSet<>(Arrays.asList(
            "ap0", "ap1", "swlan0", "swlan1", "softap0", "softap1",
            "sap0", "sap1", "wlan1", "wlan2", "wlan3", "wl0.1", "tether0",
            "ap_br_wlan1", "ap_br_wlan2", "ap_br_wlan3"
    ));

    public static class HotspotInfo {
        public boolean active;
        public String iface = "";
        public String gatewayIp = "";
        public String subnetPrefix = ""; // e.g. "10.37.21."
        public int prefixLength = 24;
        public String ssid = "";
        public String detectionSource = "";
        public boolean wifiClientEnabled = false;
        public String diagnostics = "";

        public String getSummaryLabel() {
            if (!active) return "Hotspot is Off";
            if (!ssid.isEmpty()) return ssid;
            if (!iface.isEmpty()) return "Active on " + iface;
            return "Hotspot Active";
        }
    }

    public static HotspotInfo inspect(Context context) {
        HotspotInfo info = new HotspotInfo();
        StringBuilder diag = new StringBuilder();
        WifiManager wm = (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);

        boolean wifiEnabled = false;
        boolean reflectionEnabled = false;

        if (wm != null) {
            try {
                wifiEnabled = wm.isWifiEnabled();
                info.wifiClientEnabled = wifiEnabled;
            } catch (Exception ignored) {
            }

            try {
                Method m = wm.getClass().getDeclaredMethod("isWifiApEnabled");
                m.setAccessible(true);
                Object res = m.invoke(wm);
                if (res instanceof Boolean && (Boolean) res) {
                    reflectionEnabled = true;
                    info.detectionSource = "WifiManager";
                }
            } catch (Exception ignored) {
            }

            if (!reflectionEnabled) {
                try {
                    Method m = wm.getClass().getDeclaredMethod("getWifiApState");
                    m.setAccessible(true);
                    Object res = m.invoke(wm);
                    if (res instanceof Integer && ((Integer) res) == 13) {
                        reflectionEnabled = true;
                        info.detectionSource = "ApState";
                    }
                } catch (Exception ignored) {
                }
            }

            try {
                Method cfgMethod = wm.getClass().getDeclaredMethod("getWifiApConfiguration");
                cfgMethod.setAccessible(true);
                Object cfg = cfgMethod.invoke(wm);
                if (cfg instanceof WifiConfiguration) {
                    String s = ((WifiConfiguration) cfg).SSID;
                    if (s != null && !s.trim().isEmpty()) {
                        info.ssid = s.replace("\"", "").trim();
                    }
                }
            } catch (Exception ignored) {
            }
        }

        diag.append("Wi-Fi Client: ").append(wifiEnabled ? "ON" : "OFF")
                .append(" | Reflection AP: ").append(reflectionEnabled ? "ON" : "unknown/blocked").append("\n");

        // Score candidate interfaces to always pick the true SoftAP interface
        int bestScore = 0;
        String bestIface = "";
        String bestIp = "";
        int bestPrefixLen = 24;
        String bestSource = "";

        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            if (ifaces != null) {
                for (NetworkInterface nif : Collections.list(ifaces)) {
                    if (!nif.isUp() || nif.isLoopback()) continue;
                    String rawName = nif.getName();
                    String name = rawName.toLowerCase(Locale.US);

                    List<InterfaceAddress> iaddrs = nif.getInterfaceAddresses();
                    for (InterfaceAddress ia : iaddrs) {
                        InetAddress addr = ia.getAddress();
                        if (!(addr instanceof Inet4Address)) continue;
                        String ip = addr.getHostAddress();
                        if (ip == null) continue;
                        int pfx = ia.getNetworkPrefixLength();
                        if (pfx <= 0 || pfx > 30) pfx = 24;

                        diag.append("• ").append(rawName).append(" → ").append(ip).append("/").append(pfx).append("\n");

                        // Skip cellular, VPN, USB-only non-WiFi tunnels, dummy interfaces
                        if (isCellularOrTunnel(name)) continue;

                        int score = 0;
                        String src = "";
                        if (isApInterfaceName(name)) {
                            score = 100;
                            src = "AP Interface (" + rawName + ")";
                        } else if (isClassicApSubnet(ip)) {
                            score = 90;
                            src = "Classic AP Subnet (" + rawName + ")";
                        } else if (name.startsWith("wlan") && !wifiEnabled && isPrivateIpv4(ip)) {
                            // Wi-Fi client is OFF, so an UP wlan* interface with a private IPv4 IS the hotspot!
                            score = 85;
                            src = "Hotspot (" + rawName + ")";
                        } else if (reflectionEnabled && name.startsWith("wlan") && isPrivateIpv4(ip)) {
                            score = 80;
                            src = "WifiManager + " + rawName;
                        } else if (!wifiEnabled && isPrivateIpv4(ip) && pfx == 24 && !name.startsWith("eth")) {
                            // Android 12-16 randomized SoftAP (e.g. 10.37.21.x/24 on bridged/OEM interface)
                            score = 70;
                            src = "SoftAP /24 (" + rawName + ")";
                        } else if (name.startsWith("wlan") && isPrivateIpv4(ip) && ip.endsWith(".1") && pfx == 24) {
                            score = 60;
                            src = "Gateway (" + rawName + ")";
                        }

                        // Slight preference for bridged ap_br_* over underlying wlan*
                        if (name.startsWith("ap_br_")) score += 5;
                        // Strong preference for /24 gateway addresses (x.x.x.x/24)
                        if (pfx == 24 && isPrivateIpv4(ip)) score += 3;

                        if (score > bestScore) {
                            bestScore = score;
                            bestIface = rawName;
                            bestIp = ip;
                            bestPrefixLen = pfx;
                            bestSource = src;
                        }
                    }
                }
            }
        } catch (Exception e) {
            diag.append("Interface error: ").append(e.getMessage()).append("\n");
        }

        if (bestScore > 0) {
            info.active = true;
            info.iface = bestIface;
            info.gatewayIp = bestIp;
            info.prefixLength = bestPrefixLen;
            int lastDot = bestIp.lastIndexOf('.');
            if (lastDot > 0) {
                info.subnetPrefix = bestIp.substring(0, lastDot + 1);
            }
            info.detectionSource = bestSource;
        } else if (reflectionEnabled) {
            info.active = true;
        }

        info.diagnostics = diag.toString().trim();
        return info;
    }

    public static boolean isApInterfaceName(String ifaceName) {
        if (ifaceName == null) return false;
        String n = ifaceName.toLowerCase(Locale.US);
        return AP_IFACE_HINTS.contains(n)
                || n.startsWith("ap_br_")
                || n.startsWith("ap0")
                || n.startsWith("ap1")
                || n.startsWith("swlan")
                || n.startsWith("softap")
                || n.startsWith("sap")
                || n.startsWith("tether");
    }

    private static boolean isCellularOrTunnel(String n) {
        return n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("pdp")
                || n.startsWith("wwan") || n.startsWith("v4-rmnet") || n.startsWith("tun")
                || n.startsWith("ppp") || n.startsWith("ipsec") || n.startsWith("dummy")
                || n.startsWith("epdg") || n.startsWith("clat") || n.startsWith("lo");
    }

    private static boolean isClassicApSubnet(String ip) {
        return ip.startsWith("192.168.43.")
                || ip.startsWith("192.168.42.")
                || ip.startsWith("192.168.49.")
                || ip.startsWith("192.168.137.")
                || ip.startsWith("172.20.10.");
    }

    private static boolean isPrivateIpv4(String ip) {
        return ip.startsWith("192.168.") || ip.startsWith("10.")
                || ip.matches("^172\\.(1[6-9]|2[0-9]|3[0-1])\\..*");
    }
}
