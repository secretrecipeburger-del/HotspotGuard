package com.hotspotguard.app.model;

import java.util.Locale;

public class ConnectedDevice {
    public String ip;
    public String mac; // Empty or "Unavailable" when restricted by Android 10+
    public String hostname;
    public String customName;
    public String note;
    public String vendor;
    public String iface;
    public String state; // REACHABLE, STALE, DELAY, ONLINE, IDLE
    public String discoveryMethod; // ARP, ip neigh, SSDP, mDNS, NetBIOS, TCP RST, Ping
    public String serviceInfo; // e.g. "LG webOS TV" or "Windows NetBIOS"
    public int latencyMs; // -1 if unknown
    public long firstSeenMs;
    public long lastSeenMs;
    public boolean online;
    public boolean trusted;
    public boolean blocked;
    public boolean sample; // True only in explicit preview mode

    public ConnectedDevice() {
        this.ip = "";
        this.mac = "";
        this.hostname = "";
        this.customName = "";
        this.note = "";
        this.vendor = "Unknown Vendor";
        this.iface = "";
        this.state = "ONLINE";
        this.discoveryMethod = "";
        this.serviceInfo = "";
        this.latencyMs = -1;
        long now = System.currentTimeMillis();
        this.firstSeenMs = now;
        this.lastSeenMs = now;
        this.online = true;
    }

    /** Stable identifier preferring MAC address when valid, otherwise IP address. */
    public String getStableKey() {
        if (hasValidMac()) {
            return mac.toUpperCase(Locale.US);
        }
        return ip == null ? "" : ip.trim();
    }

    public boolean hasValidMac() {
        return mac != null && mac.matches("(?i)^([0-9a-f]{2}:){5}[0-9a-f]{2}$")
                && !"00:00:00:00:00:00".equals(mac);
    }

    public String getDisplayName() {
        if (customName != null && !customName.trim().isEmpty()) {
            return customName.trim();
        }
        if (hostname != null && !hostname.trim().isEmpty()
                && !hostname.equals(ip)) {
            return hostname.trim();
        }
        if (vendor != null && !vendor.trim().isEmpty()
                && !"Unknown Vendor".equals(vendor)
                && !"Randomized / Private MAC".equals(vendor)) {
            return vendor + " Device";
        }
        if (ip != null && !ip.isEmpty()) {
            int dot = ip.lastIndexOf('.');
            String suffix = dot >= 0 && dot < ip.length() - 1 ? ip.substring(dot + 1) : ip;
            return "Device ." + suffix;
        }
        return "Unknown Device";
    }

    public boolean isRandomizedMac() {
        if (!hasValidMac()) return false;
        try {
            int firstByte = Integer.parseInt(mac.substring(0, 2), 16);
            // Locally administered bit (bit 1 of first octet) indicates randomized MAC
            return (firstByte & 0x02) != 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    public String getDeviceType() {
        String combined = (getDisplayName() + " " + hostname + " " + vendor).toLowerCase(Locale.US);
        if (combined.contains("macbook") || combined.contains("thinkpad") || combined.contains("laptop")
                || combined.contains("windows") || combined.contains("desktop") || combined.contains("dell")
                || combined.contains("hp ") || combined.contains("lenovo") || combined.contains("asus")
                || combined.contains("intel") || combined.contains("realtek")) {
            return "laptop";
        }
        if (combined.contains("esp") || combined.contains("raspberry") || combined.contains("tuya")
                || combined.contains("iot") || combined.contains("camera") || combined.contains("tv")
                || combined.contains("roku") || combined.contains("fire") || combined.contains("chromecast")
                || combined.contains("smart") || combined.contains("tp-link")) {
            return "iot";
        }
        return "phone";
    }
}
