package com.hotspotguard.app.model;

import java.util.Locale;

public class BlockedEntry {
    public String key;        // Normalized MAC or IP
    public String mac;
    public String ip;
    public String label;
    public String vendor;
    public String mode;       // "ROOT_IPTABLES" or "WATCHLIST"
    public boolean activeRule;
    public long blockedAtMs;

    public BlockedEntry() {
        this.key = "";
        this.mac = "";
        this.ip = "";
        this.label = "Blocked Device";
        this.vendor = "";
        this.mode = "WATCHLIST";
        this.activeRule = false;
        this.blockedAtMs = System.currentTimeMillis();
    }

    public boolean hasValidMac() {
        return mac != null && mac.matches("(?i)^([0-9a-f]{2}:){5}[0-9a-f]{2}$")
                && !"00:00:00:00:00:00".equals(mac);
    }

    public String getTargetSummary() {
        if (hasValidMac() && ip != null && !ip.isEmpty()) {
            return mac.toUpperCase(Locale.US) + "  •  " + ip;
        }
        if (hasValidMac()) {
            return mac.toUpperCase(Locale.US);
        }
        return ip == null ? key : ip;
    }
}
