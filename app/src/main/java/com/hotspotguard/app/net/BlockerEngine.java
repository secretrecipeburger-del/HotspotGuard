package com.hotspotguard.app.net;

import com.hotspotguard.app.data.AppStorage;
import com.hotspotguard.app.model.BlockedEntry;
import com.hotspotguard.app.model.ConnectedDevice;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Manages blocking of hotspot clients:
 * - On rooted devices: real firewall DROP rules via iptables (FORWARD, INPUT, OUTPUT)
 * - On non-root devices: honest Watchlist mode (highlights device, alerts on reconnect,
 *   copies MAC/IP to clipboard for instant native Hotspot Settings blocking).
 */
public class BlockerEngine {

    private static final String COMMENT_TAG = "HotspotGuard";
    private static Boolean cachedRootStatus = null;

    public static class ActionResult {
        public boolean success;
        public boolean usedRootFirewall;
        public String message;

        public ActionResult(boolean success, boolean usedRootFirewall, String message) {
            this.success = success;
            this.usedRootFirewall = usedRootFirewall;
            this.message = message;
        }
    }

    public static boolean isValidMac(String mac) {
        return mac != null && mac.trim().matches("(?i)^([0-9a-f]{2}:){5}[0-9a-f]{2}$");
    }

    public static boolean isValidIpv4(String ip) {
        if (ip == null) return false;
        String[] parts = ip.trim().split("\\.");
        if (parts.length != 4) return false;
        try {
            for (String p : parts) {
                int n = Integer.parseInt(p);
                if (n < 0 || n > 255) return false;
            }
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    public static boolean isRootAvailableCached() {
        return Boolean.TRUE.equals(cachedRootStatus);
    }

    public static boolean checkRootAccess(boolean forceRecheck) {
        if (!forceRecheck && cachedRootStatus != null) {
            return cachedRootStatus;
        }
        String out = execSu("id");
        boolean ok = out != null && out.contains("uid=0");
        cachedRootStatus = ok;
        return ok;
    }

    public static ActionResult blockDevice(AppStorage storage, ConnectedDevice device, boolean tryRoot) {
        BlockedEntry entry = new BlockedEntry();
        entry.key = device.getStableKey();
        entry.mac = device.hasValidMac() ? device.mac.toUpperCase(Locale.US) : "";
        entry.ip = isValidIpv4(device.ip) ? device.ip.trim() : "";
        entry.label = device.getDisplayName();
        entry.vendor = device.vendor;
        entry.blockedAtMs = System.currentTimeMillis();

        if (entry.key.isEmpty()) {
            return new ActionResult(false, false, "No valid MAC or IP address to block.");
        }

        boolean rootOk = tryRoot && checkRootAccess(false);
        if (rootOk && !device.sample) {
            boolean applied = applyIptablesBlock(entry.mac, entry.ip);
            if (applied) {
                entry.mode = "ROOT_IPTABLES";
                entry.activeRule = true;
                storage.upsertBlocked(entry);
                device.blocked = true;
                return new ActionResult(true, true,
                        "Blocked via root firewall (iptables). Internet & local access dropped.");
            }
        }

        entry.mode = "WATCHLIST";
        entry.activeRule = false;
        storage.upsertBlocked(entry);
        device.blocked = true;

        String msg = rootOk
                ? "Added to Watchlist (iptables rule could not be applied)."
                : "Added to Watchlist. Copy MAC & open Hotspot Settings to block natively.";
        return new ActionResult(true, false, msg);
    }

    public static ActionResult blockManual(AppStorage storage, String macOrIp, String label, boolean tryRoot) {
        String raw = macOrIp == null ? "" : macOrIp.trim().toUpperCase(Locale.US);
        BlockedEntry entry = new BlockedEntry();
        entry.label = (label == null || label.trim().isEmpty()) ? "Manual Entry" : label.trim();
        entry.blockedAtMs = System.currentTimeMillis();

        if (isValidMac(raw)) {
            entry.mac = raw;
            entry.key = raw;
        } else if (isValidIpv4(raw)) {
            entry.ip = raw;
            entry.key = raw;
        } else {
            return new ActionResult(false, false, "Enter a valid MAC (AA:BB:CC:DD:EE:FF) or IPv4 address.");
        }

        boolean rootOk = tryRoot && checkRootAccess(false);
        if (rootOk) {
            boolean applied = applyIptablesBlock(entry.mac, entry.ip);
            if (applied) {
                entry.mode = "ROOT_IPTABLES";
                entry.activeRule = true;
                storage.upsertBlocked(entry);
                return new ActionResult(true, true, "Firewall rule applied for " + raw);
            }
        }

        entry.mode = "WATCHLIST";
        entry.activeRule = false;
        storage.upsertBlocked(entry);
        return new ActionResult(true, false, "Added " + raw + " to Watchlist.");
    }

    public static ActionResult unblockEntry(AppStorage storage, BlockedEntry entry) {
        boolean removedRule = false;
        if (entry.activeRule && isRootAvailableCached()) {
            removedRule = removeIptablesBlock(entry.mac, entry.ip);
        }
        storage.removeBlocked(entry.key);
        if (removedRule) {
            return new ActionResult(true, true, "Unblocked and removed firewall rule.");
        }
        return new ActionResult(true, false, "Removed from blocklist.");
    }

    public static ActionResult clearAllFirewallRules() {
        if (!checkRootAccess(false)) {
            return new ActionResult(false, false, "Root access not available.");
        }
        // Delete only rules added by HotspotGuard (safe, leaves system rules untouched)
        String script = "for chain in FORWARD INPUT OUTPUT; do "
                + "iptables -S $chain 2>/dev/null | grep '" + COMMENT_TAG + "' | "
                + "sed 's/^-A /-D /' | while read rule; do iptables $rule 2>/dev/null; done; "
                + "done";
        execSu(script);
        return new ActionResult(true, true, "Cleared HotspotGuard iptables rules.");
    }

    private static boolean applyIptablesBlock(String mac, String ip) {
        // Strict validation prevents any shell injection
        boolean hasMac = isValidMac(mac);
        boolean hasIp = isValidIpv4(ip);
        if (!hasMac && !hasIp) return false;

        String comment = "-m comment --comment " + COMMENT_TAG;
        StringBuilder sb = new StringBuilder();
        if (hasMac) {
            String m = mac.trim().toUpperCase(Locale.US);
            // Remove duplicates first
            sb.append("iptables -D FORWARD -m mac --mac-source ").append(m).append(" -j DROP ").append(comment).append(" 2>/dev/null; ");
            sb.append("iptables -I FORWARD 1 -m mac --mac-source ").append(m).append(" ").append(comment).append(" -j DROP ")
                    .append("|| iptables -I FORWARD 1 -m mac --mac-source ").append(m).append(" -j DROP; ");
            sb.append("iptables -I INPUT 1 -m mac --mac-source ").append(m).append(" ").append(comment).append(" -j DROP ")
                    .append("|| iptables -I INPUT 1 -m mac --mac-source ").append(m).append(" -j DROP; ");
        }
        if (hasIp) {
            String addr = ip.trim();
            sb.append("iptables -I FORWARD 1 -s ").append(addr).append(" ").append(comment).append(" -j DROP ")
                    .append("|| iptables -I FORWARD 1 -s ").append(addr).append(" -j DROP; ");
            sb.append("iptables -I FORWARD 1 -d ").append(addr).append(" ").append(comment).append(" -j DROP ")
                    .append("|| iptables -I FORWARD 1 -d ").append(addr).append(" -j DROP; ");
            sb.append("iptables -I INPUT 1 -s ").append(addr).append(" ").append(comment).append(" -j DROP ")
                    .append("|| iptables -I INPUT 1 -s ").append(addr).append(" -j DROP; ");
            sb.append("iptables -I OUTPUT 1 -d ").append(addr).append(" ").append(comment).append(" -j DROP ")
                    .append("|| iptables -I OUTPUT 1 -d ").append(addr).append(" -j DROP; ");
        }
        sb.append("echo HG_OK");
        String out = execSu(sb.toString());
        return out != null && out.contains("HG_OK");
    }

    private static boolean removeIptablesBlock(String mac, String ip) {
        boolean hasMac = isValidMac(mac);
        boolean hasIp = isValidIpv4(ip);
        if (!hasMac && !hasIp) return false;

        String comment = "-m comment --comment " + COMMENT_TAG;
        StringBuilder sb = new StringBuilder();
        if (hasMac) {
            String m = mac.trim().toUpperCase(Locale.US);
            sb.append("iptables -D FORWARD -m mac --mac-source ").append(m).append(" ").append(comment).append(" -j DROP 2>/dev/null; ");
            sb.append("iptables -D FORWARD -m mac --mac-source ").append(m).append(" -j DROP 2>/dev/null; ");
            sb.append("iptables -D INPUT -m mac --mac-source ").append(m).append(" ").append(comment).append(" -j DROP 2>/dev/null; ");
            sb.append("iptables -D INPUT -m mac --mac-source ").append(m).append(" -j DROP 2>/dev/null; ");
        }
        if (hasIp) {
            String addr = ip.trim();
            sb.append("iptables -D FORWARD -s ").append(addr).append(" ").append(comment).append(" -j DROP 2>/dev/null; ");
            sb.append("iptables -D FORWARD -s ").append(addr).append(" -j DROP 2>/dev/null; ");
            sb.append("iptables -D FORWARD -d ").append(addr).append(" ").append(comment).append(" -j DROP 2>/dev/null; ");
            sb.append("iptables -D FORWARD -d ").append(addr).append(" -j DROP 2>/dev/null; ");
            sb.append("iptables -D INPUT -s ").append(addr).append(" ").append(comment).append(" -j DROP 2>/dev/null; ");
            sb.append("iptables -D INPUT -s ").append(addr).append(" -j DROP 2>/dev/null; ");
            sb.append("iptables -D OUTPUT -d ").append(addr).append(" ").append(comment).append(" -j DROP 2>/dev/null; ");
            sb.append("iptables -D OUTPUT -d ").append(addr).append(" -j DROP 2>/dev/null; ");
        }
        sb.append("echo HG_DEL");
        String out = execSu(sb.toString());
        return out != null && out.contains("HG_DEL");
    }

    private static String execSu(String cmd) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
            StringBuilder out = new StringBuilder();
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String line;
            while ((line = br.readLine()) != null) {
                out.append(line).append('\n');
            }
            p.waitFor(4, TimeUnit.SECONDS);
            return out.toString();
        } catch (Exception e) {
            return null;
        } finally {
            if (p != null) p.destroy();
        }
    }
}
