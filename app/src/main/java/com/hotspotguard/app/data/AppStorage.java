package com.hotspotguard.app.data;

import android.content.Context;
import android.content.SharedPreferences;

import com.hotspotguard.app.model.BlockedEntry;
import com.hotspotguard.app.model.ConnectedDevice;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Lightweight local persistence backed by SharedPreferences + JSON.
 */
public class AppStorage {
    private static final String PREFS = "hotspot_guard_prefs";
    private static final String KEY_BLOCKED = "blocked_entries";
    private static final String KEY_NICKNAMES = "nicknames";
    private static final String KEY_NOTES = "notes";
    private static final String KEY_TRUSTED = "trusted_keys";
    private static final String KEY_SEEN_KEYS = "seen_keys";
    private static final String KEY_FIRST_SEEN = "first_seen_map";
    private static final String KEY_HISTORY = "device_history";
    private static final String KEY_REFRESH_SEC = "refresh_interval_sec";
    private static final String KEY_ALERT_NEW = "alert_new_device";
    private static final String KEY_ALERT_BLOCKED = "alert_blocked_device";
    private static final String KEY_MONITOR_ENABLED = "monitor_enabled";
    private static final String KEY_DEMO_MODE = "demo_mode";

    private final SharedPreferences prefs;

    public AppStorage(Context context) {
        this.prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public int getRefreshIntervalSec() {
        return prefs.getInt(KEY_REFRESH_SEC, 10);
    }

    public void setRefreshIntervalSec(int sec) {
        prefs.edit().putInt(KEY_REFRESH_SEC, sec).apply();
    }

    public boolean isAlertNewDevice() {
        return prefs.getBoolean(KEY_ALERT_NEW, true);
    }

    public void setAlertNewDevice(boolean enabled) {
        prefs.edit().putBoolean(KEY_ALERT_NEW, enabled).apply();
    }

    public boolean isAlertBlockedDevice() {
        return prefs.getBoolean(KEY_ALERT_BLOCKED, true);
    }

    public void setAlertBlockedDevice(boolean enabled) {
        prefs.edit().putBoolean(KEY_ALERT_BLOCKED, enabled).apply();
    }

    public boolean isMonitorEnabled() {
        return prefs.getBoolean(KEY_MONITOR_ENABLED, false);
    }

    public void setMonitorEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_MONITOR_ENABLED, enabled).apply();
    }

    public boolean isDemoMode() {
        return prefs.getBoolean(KEY_DEMO_MODE, false);
    }

    public void setDemoMode(boolean enabled) {
        prefs.edit().putBoolean(KEY_DEMO_MODE, enabled).apply();
    }

    // --- Nicknames & notes ---

    public String getNickname(String key) {
        return getStringMap(KEY_NICKNAMES).getOrDefault(norm(key), "");
    }

    public void setNickname(String key, String name) {
        Map<String, String> map = getStringMap(KEY_NICKNAMES);
        if (name == null || name.trim().isEmpty()) {
            map.remove(norm(key));
        } else {
            map.put(norm(key), name.trim());
        }
        saveStringMap(KEY_NICKNAMES, map);
    }

    public String getNote(String key) {
        return getStringMap(KEY_NOTES).getOrDefault(norm(key), "");
    }

    public void setNote(String key, String note) {
        Map<String, String> map = getStringMap(KEY_NOTES);
        if (note == null || note.trim().isEmpty()) {
            map.remove(norm(key));
        } else {
            map.put(norm(key), note.trim());
        }
        saveStringMap(KEY_NOTES, map);
    }

    // --- Trusted ---

    public Set<String> getTrustedKeys() {
        return new HashSet<>(prefs.getStringSet(KEY_TRUSTED, new HashSet<>()));
    }

    public boolean isTrusted(String key) {
        return getTrustedKeys().contains(norm(key));
    }

    public void setTrusted(String key, boolean trusted) {
        Set<String> set = getTrustedKeys();
        if (trusted) set.add(norm(key));
        else set.remove(norm(key));
        prefs.edit().putStringSet(KEY_TRUSTED, set).apply();
    }

    // --- Seen keys & first seen timestamps ---

    public Set<String> getSeenKeys() {
        return new HashSet<>(prefs.getStringSet(KEY_SEEN_KEYS, new HashSet<>()));
    }

    public void markSeen(String key) {
        String nk = norm(key);
        if (nk.isEmpty()) return;
        Set<String> seen = getSeenKeys();
        if (!seen.contains(nk)) {
            seen.add(nk);
            prefs.edit().putStringSet(KEY_SEEN_KEYS, seen).apply();
        }
    }

    public long getOrRecordFirstSeen(String key, long nowMs) {
        String nk = norm(key);
        if (nk.isEmpty()) return nowMs;
        Map<String, String> map = getStringMap(KEY_FIRST_SEEN);
        String existing = map.get(nk);
        if (existing != null) {
            try {
                return Long.parseLong(existing);
            } catch (NumberFormatException ignored) {
            }
        }
        map.put(nk, String.valueOf(nowMs));
        saveStringMap(KEY_FIRST_SEEN, map);
        return nowMs;
    }

    // --- Blocked list ---

    public List<BlockedEntry> getBlockedEntries() {
        List<BlockedEntry> list = new ArrayList<>();
        String raw = prefs.getString(KEY_BLOCKED, "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                BlockedEntry e = new BlockedEntry();
                e.key = o.optString("key", "");
                e.mac = o.optString("mac", "");
                e.ip = o.optString("ip", "");
                e.label = o.optString("label", "Blocked Device");
                e.vendor = o.optString("vendor", "");
                e.mode = o.optString("mode", "WATCHLIST");
                e.activeRule = o.optBoolean("activeRule", false);
                e.blockedAtMs = o.optLong("blockedAtMs", System.currentTimeMillis());
                if (!e.key.isEmpty()) {
                    list.add(e);
                }
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public void saveBlockedEntries(List<BlockedEntry> entries) {
        JSONArray arr = new JSONArray();
        for (BlockedEntry e : entries) {
            try {
                JSONObject o = new JSONObject();
                o.put("key", norm(e.key));
                o.put("mac", e.mac == null ? "" : e.mac.toUpperCase(Locale.US));
                o.put("ip", e.ip == null ? "" : e.ip);
                o.put("label", e.label == null ? "Blocked Device" : e.label);
                o.put("vendor", e.vendor == null ? "" : e.vendor);
                o.put("mode", e.mode == null ? "WATCHLIST" : e.mode);
                o.put("activeRule", e.activeRule);
                o.put("blockedAtMs", e.blockedAtMs);
                arr.put(o);
            } catch (Exception ignored) {
            }
        }
        prefs.edit().putString(KEY_BLOCKED, arr.toString()).apply();
    }

    public boolean isBlocked(String key, String mac, String ip) {
        List<BlockedEntry> list = getBlockedEntries();
        String nk = norm(key);
        String nmac = norm(mac);
        String nip = norm(ip);
        for (BlockedEntry e : list) {
            if (!nk.isEmpty() && nk.equals(norm(e.key))) return true;
            if (!nmac.isEmpty() && nmac.equals(norm(e.mac))) return true;
            if (!nip.isEmpty() && nip.equals(norm(e.ip)) && e.mac.isEmpty()) return true;
        }
        return false;
    }

    public void upsertBlocked(BlockedEntry entry) {
        List<BlockedEntry> list = getBlockedEntries();
        String target = norm(entry.key);
        boolean found = false;
        for (int i = 0; i < list.size(); i++) {
            if (norm(list.get(i).key).equals(target)) {
                list.set(i, entry);
                found = true;
                break;
            }
        }
        if (!found) {
            list.add(0, entry);
        }
        saveBlockedEntries(list);
    }

    public void removeBlocked(String key) {
        List<BlockedEntry> list = getBlockedEntries();
        String target = norm(key);
        for (int i = list.size() - 1; i >= 0; i--) {
            if (norm(list.get(i).key).equals(target)) {
                list.remove(i);
            }
        }
        saveBlockedEntries(list);
    }

    // --- History export ---

    public void recordDeviceHistory(List<ConnectedDevice> devices) {
        if (devices == null || devices.isEmpty()) return;
        JSONObject hist;
        try {
            hist = new JSONObject(prefs.getString(KEY_HISTORY, "{}"));
        } catch (Exception e) {
            hist = new JSONObject();
        }
        for (ConnectedDevice d : devices) {
            if (d.sample) continue;
            String k = norm(d.getStableKey());
            if (k.isEmpty()) continue;
            try {
                JSONObject item = new JSONObject();
                item.put("name", d.getDisplayName());
                item.put("ip", d.ip);
                item.put("mac", d.mac);
                item.put("vendor", d.vendor);
                item.put("iface", d.iface);
                item.put("firstSeen", d.firstSeenMs);
                item.put("lastSeen", d.lastSeenMs);
                item.put("trusted", d.trusted);
                item.put("blocked", d.blocked);
                hist.put(k, item);
            } catch (Exception ignored) {
            }
        }
        prefs.edit().putString(KEY_HISTORY, hist.toString()).apply();
    }

    public String getHistoryJsonPretty() {
        try {
            JSONObject obj = new JSONObject(prefs.getString(KEY_HISTORY, "{}"));
            return obj.toString(2);
        } catch (Exception e) {
            return "{}";
        }
    }

    public void enrichDevice(ConnectedDevice d) {
        String key = d.getStableKey();
        String nick = getNickname(key);
        if (!nick.isEmpty()) d.customName = nick;
        d.note = getNote(key);
        d.trusted = isTrusted(key);
        d.blocked = isBlocked(key, d.mac, d.ip);
        d.firstSeenMs = getOrRecordFirstSeen(key, d.firstSeenMs);
    }

    // --- Helpers ---

    private Map<String, String> getStringMap(String prefKey) {
        Map<String, String> map = new HashMap<>();
        String raw = prefs.getString(prefKey, "{}");
        try {
            JSONObject obj = new JSONObject(raw);
            Iterator<String> it = obj.keys();
            while (it.hasNext()) {
                String k = it.next();
                map.put(k, obj.optString(k, ""));
            }
        } catch (Exception ignored) {
        }
        return map;
    }

    private void saveStringMap(String prefKey, Map<String, String> map) {
        JSONObject obj = new JSONObject();
        for (Map.Entry<String, String> entry : map.entrySet()) {
            try {
                obj.put(entry.getKey(), entry.getValue());
            } catch (Exception ignored) {
            }
        }
        prefs.edit().putString(prefKey, obj.toString()).apply();
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim().toUpperCase(Locale.US);
    }
}
