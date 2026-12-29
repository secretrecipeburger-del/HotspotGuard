package com.hotspotguard.app.net;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.provider.Settings;
import android.widget.Toast;

import java.util.Locale;

/**
 * Helper to open the phone's native Hotspot / Tethering settings and display
 * manufacturer-specific native blocklist instructions for non-root users.
 */
public class OemHelper {

    public static void openHotspotSettings(Context context) {
        Intent[] candidates = new Intent[]{
                new Intent().setComponent(new ComponentName(
                        "com.android.settings", "com.android.settings.TetherSettings")),
                new Intent().setComponent(new ComponentName(
                        "com.android.settings", "com.android.settings.wifi.tether.WifiTetherSettings")),
                new Intent(Settings.ACTION_WIRELESS_SETTINGS),
                new Intent(Settings.ACTION_SETTINGS)
        };
        for (Intent i : candidates) {
            try {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(i);
                return;
            } catch (Exception ignored) {
            }
        }
        Toast.makeText(context, "Could not open Hotspot Settings automatically.", Toast.LENGTH_SHORT).show();
    }

    public static void copyToClipboard(Context context, String label, String text) {
        if (text == null || text.isEmpty()) return;
        ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
            Toast.makeText(context, "Copied: " + text, Toast.LENGTH_SHORT).show();
        }
    }

    public static String getManufacturerLabel() {
        String m = Build.MANUFACTURER == null ? "Android" : Build.MANUFACTURER;
        return m.substring(0, 1).toUpperCase(Locale.US) + m.substring(1);
    }

    public static String getNativeBlockGuide() {
        String m = (Build.MANUFACTURER == null ? "" : Build.MANUFACTURER).toLowerCase(Locale.US);
        if (m.contains("xiaomi") || m.contains("redmi") || m.contains("poco")) {
            return "Xiaomi / Redmi / Poco (MIUI / HyperOS):\n"
                    + "Settings → Portable Hotspot → Connected devices → Tap the device → Blocklist.";
        }
        if (m.contains("samsung")) {
            return "Samsung (One UI):\n"
                    + "Settings → Connections → Mobile Hotspot and Tethering → Mobile Hotspot → Connected devices / Allowed devices.";
        }
        if (m.contains("oneplus") || m.contains("oppo") || m.contains("realme")) {
            return "OnePlus / Realme / OPPO (OxygenOS / ColorOS):\n"
                    + "Settings → Connection & sharing → Personal hotspot → Connection management → Blocklist.";
        }
        if (m.contains("vivo") || m.contains("iqoo")) {
            return "Vivo / iQOO (FuntouchOS):\n"
                    + "Settings → Network & internet → Hotspot & tethering → Wi-Fi hotspot → Connected devices / Max connections.";
        }
        if (m.contains("motorola") || m.contains("moto")) {
            return "Motorola (MyUX / HelloUI):\n"
                    + "Settings → Network & internet → Hotspot & tethering → Wi-Fi hotspot → Manage devices → Manage allowed devices / Device limit.";
        }
        if (m.contains("google")) {
            return "Google Pixel:\n"
                    + "Pixel does not include a per-MAC blocklist natively. Change your hotspot password or lower the device limit under Hotspot & tethering.";
        }
        return "Non-Root Blocking Tip:\n"
                + "Open Hotspot Settings → Connected devices / Blocklist, paste the copied MAC address, or rotate your hotspot password to kick unknown users.";
    }
}
