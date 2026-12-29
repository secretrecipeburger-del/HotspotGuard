package com.hotspotguard.app.data;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Compact offline OUI (Organizationally Unique Identifier) prefix lookup.
 * Zero network calls, zero APK bloat.
 */
public final class VendorLookup {
    private static final Map<String, String> OUI = new HashMap<>();

    static {
        // Apple
        put("Apple", "00:03:93", "00:05:02", "00:0A:95", "00:11:24", "00:17:F2", "00:1E:C2",
                "00:25:00", "04:0C:CE", "08:66:98", "10:40:F3", "14:10:9F", "18:AF:61", "1C:36:BB",
                "20:AB:37", "24:A0:74", "28:CF:E9", "2C:BE:08", "34:15:9E", "38:C9:86", "3C:15:C2",
                "40:6C:8F", "44:D8:84", "4C:57:CA", "54:26:96", "58:55:CA", "5C:F9:38", "60:03:08",
                "64:B0:A6", "68:5B:35", "6C:40:08", "70:DE:E2", "78:31:C1", "7C:D1:C3", "80:E6:50",
                "84:FC:FE", "88:66:5A", "8C:85:90", "90:72:40", "98:01:A7", "9C:20:7B", "A4:5E:60",
                "A8:66:7F", "AC:BC:32", "B0:65:BD", "B8:09:8A", "BC:52:B7", "C4:2C:03", "CC:25:EF",
                "D0:23:DB", "D4:9A:20", "DC:2B:2A", "E0:AC:CB", "E4:CE:8F", "E8:80:2E", "F0:18:98",
                "F4:5C:89", "F8:1E:DF", "FC:FC:48");

        // Samsung
        put("Samsung", "00:07:AB", "00:12:FB", "00:15:99", "00:17:D5", "00:1A:8A", "00:1D:25",
                "00:21:19", "00:26:37", "08:D4:2B", "10:1D:C0", "14:49:E0", "18:3A:2D", "1C:62:B8",
                "24:4B:81", "28:98:7B", "30:CD:A7", "34:23:BA", "38:01:97", "3C:BB:FD", "40:0E:85",
                "48:44:F7", "50:01:BB", "50:CC:F8", "58:C3:8B", "5C:0A:5B", "60:AF:6D", "64:B8:53",
                "6C:2F:2C", "70:F9:27", "78:47:1D", "80:65:6D", "84:25:DB", "88:32:9B", "8C:77:12",
                "90:18:7C", "94:63:D1", "9C:02:98", "A0:82:1F", "A8:06:00", "AC:5F:3E", "B4:3A:28",
                "B8:5E:7B", "C0:BD:D1", "C4:73:1E", "CC:07:AB", "D0:22:BE", "D8:90:E8", "E4:40:E2",
                "E8:50:8B", "F0:25:B7", "F4:42:8F", "FC:A1:3E");

        // Xiaomi / Redmi / Poco
        put("Xiaomi", "04:CF:8C", "0C:1D:AF", "10:2A:B3", "14:F6:5A", "18:59:36", "20:82:C0",
                "28:6C:07", "34:80:B3", "38:A4:ED", "4C:49:E3", "50:64:2B", "58:44:98", "64:09:80",
                "64:CC:2E", "68:DF:DD", "74:23:44", "78:11:DC", "7C:1D:D9", "8C:BE:BE", "98:FA:E3",
                "A4:50:46", "AC:C1:EE", "B0:E2:35", "C4:0B:CB", "D4:97:0B", "E4:46:DA", "F4:8B:32",
                "F8:A4:5F", "FC:64:BA");

        // OnePlus
        put("OnePlus", "2C:26:5F", "64:A2:F9", "94:65:2D", "A0:91:A2", "AC:37:43", "C0:EE:FB");

        // OPPO / Realme
        put("OPPO / Realme", "00:C3:F4", "1C:77:F6", "20:3D:B2", "30:E1:71", "3C:FA:43", "40:4E:36",
                "58:A6:39", "6C:5C:14", "74:A5:28", "84:10:0D", "8C:0E:E3", "94:D0:29", "98:29:A6",
                "B4:43:0D", "C4:9F:4C", "D0:37:42", "E8:BB:A8", "F4:0E:22");

        // Vivo
        put("Vivo", "08:7C:39", "14:4C:1A", "20:A9:9B", "2C:59:8A", "34:8E:89", "44:4E:6D",
                "5C:2E:59", "70:47:60", "88:75:98", "9C:8C:6E", "AC:B5:7D", "C8:D7:78", "E0:75:0A");

        // Google
        put("Google", "00:1A:11", "08:9E:08", "18:D6:C7", "3C:5A:B4", "48:D6:D5", "54:60:09",
                "6C:AD:F8", "7C:2E:BD", "94:EB:2C", "A4:77:33", "D8:6C:63", "F4:F5:D8", "F8:8F:CA");

        // Huawei / Honor
        put("Huawei", "00:18:82", "00:25:9E", "04:BD:70", "0C:96:BF", "14:B9:68", "20:0B:C7",
                "28:31:52", "34:6B:D3", "48:46:FB", "5C:B3:95", "70:72:3C", "88:53:D4", "A4:99:47",
                "BC:76:70", "C8:D1:5E", "E0:24:7F", "F4:55:9C");

        // Motorola / Nokia / Sony / LG
        put("Motorola", "00:08:0E", "00:11:1A", "1C:56:FE", "40:78:6A", "60:BE:B5", "80:6C:1B", "A4:70:D6", "CC:61:E5");
        put("Sony", "00:01:4A", "00:13:A9", "00:1D:BA", "18:00:2D", "30:75:12", "58:17:0C", "A8:E3:EE");
        put("LG", "00:1C:62", "00:1E:75", "10:68:3F", "20:3D:BD", "38:8C:50", "3C:F0:83", "58:A2:B5", "78:5D:C8", "A8:23:FE", "B4:E6:2A", "C4:36:6C");
        put("Nokia", "00:02:EE", "00:12:62", "00:19:4F", "00:21:08", "20:31:EB", "44:D4:E0");

        // PCs & Wi-Fi Chipsets
        put("Intel", "00:02:B3", "00:0E:35", "00:13:02", "00:1B:77", "00:21:5C", "00:24:D7",
                "08:11:96", "14:AB:C5", "24:77:03", "34:13:E8", "44:85:00", "48:51:B7", "5C:51:4F", "64:80:99",
                "78:92:9C", "80:86:F2", "94:65:9C", "A4:4E:31", "B4:6D:83", "C8:5B:76", "DC:53:60",
                "E4:A4:71", "F4:06:69");
        put("Realtek", "00:E0:4C", "10:7B:44", "20:1A:06", "48:5D:60", "74:DA:38", "80:1F:02", "98:DE:D0", "EC:08:6B");
        put("Qualcomm", "00:03:7F", "00:0A:F5", "00:A0:C6", "1C:65:9D", "2C:41:38", "68:09:27", "8C:FD:F0");
        put("MediaTek", "00:0C:E7", "08:10:7B", "14:2E:5E", "2C:DC:AD", "54:27:1E", "78:02:F8");
        put("Broadcom", "00:10:18", "00:14:A5", "00:90:4C", "20:AA:4B", "B8:27:EB");
        put("Dell", "00:08:74", "00:14:22", "14:FE:B5", "18:03:73", "24:B6:FD", "B8:AC:6F", "D4:BE:D9");
        put("HP", "00:01:E6", "00:11:0A", "10:60:4B", "1C:C1:DE", "3C:D9:2B", "68:B5:99", "9C:8E:99");
        put("Lenovo", "00:06:1B", "00:21:CC", "28:D2:44", "50:7B:9D", "54:EE:75", "60:67:20", "C8:DD:C9");
        put("ASUS", "00:0C:6E", "04:D4:C4", "10:BF:48", "1C:87:2C", "2C:56:DC", "38:D5:47", "50:46:5D", "AC:9E:17");
        put("Microsoft", "00:0D:3A", "00:12:5A", "00:15:5D", "00:50:F2", "28:18:78", "7C:1E:52", "DC:B4:C4");

        // IoT / Smart / Networking
        put("TP-Link", "00:27:19", "14:CC:20", "18:A6:F7", "30:B5:C2", "50:C7:BF", "60:E3:27", "90:F6:52", "C0:4A:00", "E8:DE:27");
        put("Espressif IoT", "18:FE:34", "24:0A:C4", "24:6F:28", "30:AE:A4", "3C:71:BF", "40:F5:20", "84:0D:8E", "A4:CF:12", "BC:DD:C2");
        put("Raspberry Pi", "B8:27:EB", "DC:A6:32", "E4:5F:01", "28:CD:C1", "D8:3A:DD");
        put("Amazon", "00:FC:8B", "0C:47:C9", "18:74:2E", "34:D2:70", "40:B4:CD", "44:65:0D", "68:37:E9", "74:C2:46", "84:D6:D0", "AC:63:BE", "F0:27:2D");
    }

    private VendorLookup() {}

    private static void put(String vendor, String... prefixes) {
        for (String p : prefixes) {
            OUI.put(p.toUpperCase(Locale.US), vendor);
        }
    }

    public static String lookup(String mac) {
        if (mac == null || mac.length() < 8) {
            return "Unknown Vendor";
        }
        String normalized = mac.trim().toUpperCase(Locale.US);
        if (!normalized.matches("^([0-9A-F]{2}:){5}[0-9A-F]{2}$")) {
            return "Unknown Vendor";
        }
        String prefix = normalized.substring(0, 8);
        String vendor = OUI.get(prefix);
        if (vendor != null) {
            return vendor;
        }
        try {
            int firstByte = Integer.parseInt(normalized.substring(0, 2), 16);
            if ((firstByte & 0x02) != 0) {
                return "Randomized / Private MAC";
            }
        } catch (NumberFormatException ignored) {
        }
        return "Unknown Vendor";
    }
}
