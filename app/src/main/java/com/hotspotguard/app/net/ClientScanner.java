package com.hotspotguard.app.net;

import android.content.Context;

import com.hotspotguard.app.data.AppStorage;
import com.hotspotguard.app.data.VendorLookup;
import com.hotspotguard.app.model.ConnectedDevice;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Discovers clients connected to the device's Wi-Fi hotspot using a layered strategy:
 * 1. /proc/net/arp (unprivileged on Android 6-9 and some OEM builds)
 * 2. `ip neigh show` (unprivileged on some builds; via `su` when root is enabled)
 * 3. Bounded subnet reachability probe (discovers active IPs & latency even on Android 10+ non-root)
 */
public class ClientScanner {

    public static class ScanResult {
        public HotspotDetector.HotspotInfo hotspot = new HotspotDetector.HotspotInfo();
        public List<ConnectedDevice> devices = new ArrayList<>();
        public boolean macRestricted = false;
        public String scanSource = "None";
        public long scannedAtMs = System.currentTimeMillis();
    }

    private static final int[] PROBE_PORTS = {80, 443, 53, 8080, 62078};

    public static ScanResult scan(Context context, AppStorage storage, boolean allowRootShell) {
        ScanResult result = new ScanResult();
        result.hotspot = HotspotDetector.inspect(context);

        Map<String, ConnectedDevice> byIp = new LinkedHashMap<>();
        boolean gotArpTable = false;

        // 1. Try reading /proc/net/arp directly (rootless)
        if (readProcArp(byIp, result.hotspot)) {
            gotArpTable = true;
            result.scanSource = "ARP Table";
        }

        // 2. Try `ip neigh show` (rootless)
        if (readIpNeigh(byIp, result.hotspot, false)) {
            gotArpTable = true;
            result.scanSource = result.scanSource.equals("None") ? "ip neigh" : result.scanSource + " + neigh";
        }

        // 3. If root is confirmed & allowed, read full neighbor table via su
        if (!gotArpTable && allowRootShell) {
            if (readIpNeigh(byIp, result.hotspot, true)) {
                gotArpTable = true;
                result.scanSource = "Root (ip neigh)";
            } else if (readProcArpViaRoot(byIp, result.hotspot)) {
                gotArpTable = true;
                result.scanSource = "Root (ARP)";
            }
        }

        // 4. If hotspot is active and we have a /24 subnet prefix, run a fast bounded reachability probe
        if (result.hotspot.active && !result.hotspot.subnetPrefix.isEmpty()) {
            boolean doFullProbe = !gotArpTable || byIp.isEmpty();
            if (doFullProbe) {
                probeSubnet(result.hotspot.subnetPrefix, result.hotspot.gatewayIp, result.hotspot.iface, byIp);
                result.scanSource = gotArpTable
                        ? result.scanSource + " + Probe"
                        : "Subnet Probe";
            } else {
                // Quick latency refresh for already-known ARP entries
                measureLatencies(new ArrayList<>(byIp.values()));
            }
        }

        // 5. Enrich vendor, hostnames, saved nicknames/notes/trust/block flags
        boolean anyMissingMac = false;
        long now = System.currentTimeMillis();
        for (ConnectedDevice d : byIp.values()) {
            d.lastSeenMs = now;
            if (d.hasValidMac()) {
                d.vendor = VendorLookup.lookup(d.mac);
            } else {
                anyMissingMac = true;
                d.vendor = "MAC Hidden (Android 10+)";
            }
            // Attempt quick hostname lookup when missing
            if (d.hostname == null || d.hostname.isEmpty()) {
                try {
                    InetAddress addr = InetAddress.getByName(d.ip);
                    String host = addr.getCanonicalHostName();
                    if (host != null && !host.equals(d.ip) && !host.isEmpty()) {
                        d.hostname = host;
                    }
                } catch (Exception ignored) {
                }
            }
            storage.enrichDevice(d);
        }

        result.macRestricted = !gotArpTable || (anyMissingMac && !byIp.isEmpty());

        List<ConnectedDevice> list = new ArrayList<>(byIp.values());
        Collections.sort(list, Comparator
                .comparing((ConnectedDevice d) -> !d.blocked)
                .thenComparing(d -> !d.online)
                .thenComparing(d -> ipSortValue(d.ip)));

        result.devices = list;
        if (!list.isEmpty()) {
            storage.recordDeviceHistory(list);
        }
        return result;
    }

    public static int pingOnceMs(String ip, int timeoutMs) {
        if (!BlockerEngine.isValidIpv4(ip)) return -1;
        long start = System.nanoTime();
        try {
            InetAddress addr = InetAddress.getByName(ip);
            if (addr.isReachable(timeoutMs)) {
                return (int) Math.max(1, (System.nanoTime() - start) / 1_000_000L);
            }
        } catch (Exception ignored) {
        }
        // Fallback TCP connect check on common mobile/PC ports (ICMP is often firewalled)
        for (int port : PROBE_PORTS) {
            long t0 = System.nanoTime();
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(ip, port), Math.min(timeoutMs, 180));
                return (int) Math.max(1, (System.nanoTime() - t0) / 1_000_000L);
            } catch (Exception ignored) {
            }
        }
        return -1;
    }

    private static boolean readProcArp(Map<String, ConnectedDevice> out, HotspotDetector.HotspotInfo hotspot) {
        File file = new File("/proc/net/arp");
        if (!file.exists() || !file.canRead()) {
            return false;
        }
        try (BufferedReader br = new BufferedReader(new FileReader(file))) {
            return parseArpStream(br, out, hotspot);
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean readProcArpViaRoot(Map<String, ConnectedDevice> out, HotspotDetector.HotspotInfo hotspot) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"su", "-c", "cat /proc/net/arp"});
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
            boolean ok = parseArpStream(br, out, hotspot);
            p.waitFor(3, TimeUnit.SECONDS);
            return ok;
        } catch (Exception e) {
            return false;
        } finally {
            if (p != null) p.destroy();
        }
    }

    private static boolean parseArpStream(BufferedReader br, Map<String, ConnectedDevice> out,
                                          HotspotDetector.HotspotInfo hotspot) throws Exception {
        String header = br.readLine();
        if (header == null) return false;
        String line;
        boolean parsedAnyLine = false;
        while ((line = br.readLine()) != null) {
            String[] parts = line.trim().split("\\s+");
            if (parts.length < 6) continue;
            parsedAnyLine = true;
            String ip = parts[0];
            String flags = parts[2];
            String mac = parts[3].toUpperCase(Locale.US);
            String iface = parts[5];

            if (!BlockerEngine.isValidIpv4(ip)) continue;
            if (!BlockerEngine.isValidMac(mac) || "00:00:00:00:00:00".equals(mac)) continue;
            if ("0x0".equalsIgnoreCase(flags)) continue;
            if (ip.equals(hotspot.gatewayIp)) continue;

            boolean matchesAp = false;
            if (!hotspot.iface.isEmpty() && hotspot.iface.equalsIgnoreCase(iface)) {
                matchesAp = true;
            } else if (HotspotDetector.isApInterfaceName(iface)) {
                matchesAp = true;
            } else if (!hotspot.subnetPrefix.isEmpty() && ip.startsWith(hotspot.subnetPrefix)) {
                matchesAp = true;
            }
            if (!matchesAp) continue;

            ConnectedDevice d = out.get(ip);
            if (d == null) d = new ConnectedDevice();
            d.ip = ip;
            d.mac = mac;
            d.iface = iface;
            d.online = true;
            d.state = "0x2".equalsIgnoreCase(flags) ? "REACHABLE" : "ONLINE";
            out.put(ip, d);
        }
        return parsedAnyLine;
    }

    private static boolean readIpNeigh(Map<String, ConnectedDevice> out,
                                       HotspotDetector.HotspotInfo hotspot,
                                       boolean useRoot) {
        Process p = null;
        try {
            String[] cmd = useRoot
                    ? new String[]{"su", "-c", "ip neigh show"}
                    : new String[]{"ip", "neigh", "show"};
            p = Runtime.getRuntime().exec(cmd);
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String line;
            boolean readAny = false;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) continue;
                readAny = true;
                // Example: 192.168.43.12 dev ap0 lladdr aa:bb:cc:dd:ee:ff REACHABLE
                String[] parts = line.split("\\s+");
                if (parts.length < 4) continue;
                String ip = parts[0];
                if (!BlockerEngine.isValidIpv4(ip)) continue;
                if (ip.equals(hotspot.gatewayIp)) continue;

                String iface = "";
                String mac = "";
                String state = parts[parts.length - 1].toUpperCase(Locale.US);
                for (int i = 1; i < parts.length - 1; i++) {
                    if ("dev".equals(parts[i])) {
                        iface = parts[i + 1];
                    } else if ("lladdr".equals(parts[i])) {
                        mac = parts[i + 1].toUpperCase(Locale.US);
                    }
                }

                if ("FAILED".equals(state) || "INCOMPLETE".equals(state)) continue;
                boolean matchesAp = (!hotspot.iface.isEmpty() && hotspot.iface.equalsIgnoreCase(iface))
                        || HotspotDetector.isApInterfaceName(iface)
                        || (!hotspot.subnetPrefix.isEmpty() && ip.startsWith(hotspot.subnetPrefix));
                if (!matchesAp) continue;

                ConnectedDevice d = out.get(ip);
                if (d == null) d = new ConnectedDevice();
                d.ip = ip;
                if (BlockerEngine.isValidMac(mac)) d.mac = mac;
                d.iface = iface;
                d.state = state;
                d.online = "REACHABLE".equals(state) || "DELAY".equals(state) || "PROBE".equals(state);
                out.put(ip, d);
            }
            p.waitFor(3, TimeUnit.SECONDS);
            return readAny;
        } catch (Exception e) {
            return false;
        } finally {
            if (p != null) p.destroy();
        }
    }

    private static void probeSubnet(String prefix, String gatewayIp, String iface,
                                    Map<String, ConnectedDevice> out) {
        ExecutorService pool = Executors.newFixedThreadPool(24);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 1; i <= 254; i++) {
            final String ip = prefix + i;
            if (ip.equals(gatewayIp)) continue;
            futures.add(pool.submit(() -> {
                int rtt = pingOnceMs(ip, 160);
                if (rtt >= 0) {
                    synchronized (out) {
                        ConnectedDevice d = out.get(ip);
                        if (d == null) d = new ConnectedDevice();
                        d.ip = ip;
                        d.iface = iface;
                        d.latencyMs = rtt;
                        d.online = true;
                        d.state = "ONLINE";
                        out.put(ip, d);
                    }
                }
            }));
        }
        pool.shutdown();
        try {
            pool.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            pool.shutdownNow();
        }
        for (Future<?> f : futures) {
            if (!f.isDone()) f.cancel(true);
        }
    }

    private static void measureLatencies(List<ConnectedDevice> devices) {
        if (devices.isEmpty()) return;
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(8, devices.size()));
        for (ConnectedDevice d : devices) {
            pool.submit(() -> {
                int rtt = pingOnceMs(d.ip, 220);
                if (rtt >= 0) {
                    d.latencyMs = rtt;
                    d.online = true;
                }
            });
        }
        pool.shutdown();
        try {
            pool.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            pool.shutdownNow();
        }
    }

    private static long ipSortValue(String ip) {
        if (!BlockerEngine.isValidIpv4(ip)) return Long.MAX_VALUE;
        String[] p = ip.split("\\.");
        long val = 0;
        for (String s : p) {
            val = (val << 8) + Integer.parseInt(s);
        }
        return val;
    }

    /** Clearly-labeled sample devices used only when the user explicitly clicks Preview Mode. */
    public static List<ConnectedDevice> getSampleDevices(AppStorage storage) {
        long now = System.currentTimeMillis();
        List<ConnectedDevice> list = new ArrayList<>();

        ConnectedDevice d1 = new ConnectedDevice();
        d1.ip = "192.168.43.104";
        d1.mac = "A4:50:46:2B:91:0F";
        d1.hostname = "Redmi-Note-13";
        d1.vendor = VendorLookup.lookup(d1.mac);
        d1.iface = "swlan0";
        d1.state = "REACHABLE";
        d1.latencyMs = 11;
        d1.firstSeenMs = now - 28 * 60_000L;
        d1.lastSeenMs = now;
        d1.online = true;
        d1.sample = true;
        storage.enrichDevice(d1);
        list.add(d1);

        ConnectedDevice d2 = new ConnectedDevice();
        d2.ip = "192.168.43.118";
        d2.mac = "48:51:B7:6D:33:E1";
        d2.hostname = "DESKTOP-R4K2";
        d2.vendor = VendorLookup.lookup(d2.mac);
        d2.iface = "swlan0";
        d2.state = "REACHABLE";
        d2.latencyMs = 6;
        d2.firstSeenMs = now - 54 * 60_000L;
        d2.lastSeenMs = now;
        d2.online = true;
        d2.trusted = true;
        d2.sample = true;
        storage.enrichDevice(d2);
        list.add(d2);

        ConnectedDevice d3 = new ConnectedDevice();
        d3.ip = "192.168.43.149";
        d3.mac = "D2:7F:1A:8C:44:92";
        d3.hostname = "";
        d3.vendor = VendorLookup.lookup(d3.mac);
        d3.iface = "swlan0";
        d3.state = "STALE";
        d3.latencyMs = 38;
        d3.firstSeenMs = now - 5 * 60_000L;
        d3.lastSeenMs = now;
        d3.online = true;
        d3.sample = true;
        storage.enrichDevice(d3);
        list.add(d3);

        return list;
    }
}
