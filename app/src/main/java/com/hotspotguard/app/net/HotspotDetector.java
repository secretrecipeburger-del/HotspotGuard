package com.hotspotguard.app.net;

import android.content.Context;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiManager;

import java.lang.reflect.Method;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;

/**
 * Detects whether Android's Wi-Fi Hotspot (SoftAP) is active and extracts
 * the active AP interface name, gateway IP, subnet prefix, and SSID if available.
 */
public class HotspotDetector {
    private static final Set<String> AP_IFACE_HINTS = new HashSet<>(Arrays.asList(
            "ap0", "ap1", "swlan0", "swlan1", "softap0", "softap1",
            "wlan1", "wlan2", "wl0.1", "tether0"
    ));

    public static class HotspotInfo {
        public boolean active;
        public String iface = "";
        public String gatewayIp = "";
        public String subnetPrefix = ""; // e.g. "192.168.43."
        public String ssid = "";
        public String detectionSource = "";

        public String getSummaryLabel() {
            if (!active) return "Hotspot is Off";
            if (!ssid.isEmpty()) return ssid;
            if (!iface.isEmpty()) return "Active on " + iface;
            return "Hotspot Active";
        }
    }

    public static HotspotInfo inspect(Context context) {
        HotspotInfo info = new HotspotInfo();
        WifiManager wm = (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);

        // 1. Check WifiManager reflection (works on Android 6-9 and many OEM skins)
        boolean reflectionEnabled = false;
        if (wm != null) {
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
                    if (res instanceof Integer) {
                        int state = (Integer) res;
                        // 13 == WIFI_AP_STATE_ENABLED (some older ROMs use 3)
                        if (state == 13) {
                            reflectionEnabled = true;
                            info.detectionSource = "ApState";
                        }
                    }
                } catch (Exception ignored) {
                }
            }

            // Try to read SSID when permitted (often restricted on Android 10+)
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

        // 2. Inspect active network interfaces to find SoftAP interface & gateway IP
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            if (ifaces != null) {
                for (NetworkInterface nif : Collections.list(ifaces)) {
                    if (!nif.isUp() || nif.isLoopback()) continue;
                    String name = nif.getName().toLowerCase();
                    boolean isHint = AP_IFACE_HINTS.contains(name)
                            || name.startsWith("ap")
                            || name.startsWith("swlan")
                            || name.startsWith("softap");

                    for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                        if (!(addr instanceof Inet4Address)) continue;
                        String ip = addr.getHostAddress();
                        if (ip == null) continue;

                        boolean isCommonApSubnet = ip.startsWith("192.168.43.")
                                || ip.startsWith("192.168.42.")
                                || ip.startsWith("192.168.49.")
                                || ip.startsWith("192.168.137.")
                                || ip.startsWith("172.20.10.");

                        if (isHint || isCommonApSubnet || (reflectionEnabled && name.startsWith("wlan") && isPrivateIpv4(ip))) {
                            info.active = true;
                            info.iface = nif.getName();
                            info.gatewayIp = ip;
                            int lastDot = ip.lastIndexOf('.');
                            if (lastDot > 0) {
                                info.subnetPrefix = ip.substring(0, lastDot + 1);
                            }
                            if (info.detectionSource.isEmpty()) {
                                info.detectionSource = "Interface (" + nif.getName() + ")";
                            }
                            return info;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }

        if (reflectionEnabled) {
            info.active = true;
        }
        return info;
    }

    public static boolean isApInterfaceName(String ifaceName) {
        if (ifaceName == null) return false;
        String n = ifaceName.toLowerCase();
        return AP_IFACE_HINTS.contains(n)
                || n.startsWith("ap")
                || n.startsWith("swlan")
                || n.startsWith("softap");
    }

    private static boolean isPrivateIpv4(String ip) {
        return ip.startsWith("192.168.") || ip.startsWith("10.")
                || ip.matches("^172\\.(1[6-9]|2[0-9]|3[0-1])\\..*");
    }
}
