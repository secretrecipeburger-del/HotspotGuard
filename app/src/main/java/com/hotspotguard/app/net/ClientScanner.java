package com.hotspotguard.app.net;

import android.content.Context;

import com.hotspotguard.app.data.AppStorage;
import com.hotspotguard.app.data.VendorLookup;
import com.hotspotguard.app.model.ConnectedDevice;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileReader;
import java.io.InputStreamReader;
import java.net.ConnectException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Multi-layer hotspot client discovery engine built to work reliably on both
 * older Android AND modern Android 10-16 non-root phones (including randomized
 * SoftAP subnets like 10.x.x.x/24).
 *
 * Layers:
 * 1. /proc/net/arp (when readable)
 * 2. `ip neigh show` (rootless when readable, or via `su` when root is enabled)
 * 3. SSDP M-SEARCH multicast (discovers Smart TVs like LG webOS, media players, PCs + friendly names)
 * 4. mDNS multicast query (discovers phones, Macs, Cast/AirPlay/TV devices)
 * 5. Parallel subnet scan with ICMP + TCP Connect/RST (ECONNREFUSED proves host is online!)
 * 6. NetBIOS NBSTAT (UDP 137) hostname lookup for Windows PCs (e.g., Lenovo laptops)
 */
public class ClientScanner {

    public static class ScanResult {
        public HotspotDetector.HotspotInfo hotspot = new HotspotDetector.HotspotInfo();
        public List<ConnectedDevice> devices = new ArrayList<>();
        public boolean macRestricted = false;
        public String scanSource = "None";
        public long scannedAtMs = System.currentTimeMillis();
    }

    // Common ports for Android/iOS phones, Windows laptops, and Smart TVs (LG webOS, Roku, Cast)
    private static final int[] FAST_PROBE_PORTS = {80, 445, 3000, 62078};
    private static final int[] FULL_CHECK_PORTS = {80, 443, 135, 139, 445, 3000, 3001, 5357, 7000, 8008, 8009, 8060, 8080, 62078};

    // NetBIOS Node Status request packet (wildcard "*")
    private static final byte[] NBSTAT_QUERY = new byte[]{
            (byte) 0x80, (byte) 0x94, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x20, 0x43, 0x4B, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41,
            0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41, 0x41,
            0x41, 0x41, 0x41, 0x41, 0x41, 0x00, 0x00, 0x21, 0x00, 0x01
    };

    public static ScanResult scan(Context context, AppStorage storage, boolean allowRootShell) {
        ScanResult result = new ScanResult();
        result.hotspot = HotspotDetector.inspect(context);

        Map<String, ConnectedDevice> byIp = new LinkedHashMap<>();
        List<String> sources = new ArrayList<>();
        boolean gotArpTable = false;

        // 1. Try reading /proc/net/arp directly (rootless on Android <10 & some OEMs)
        if (readProcArp(byIp, result.hotspot)) {
            gotArpTable = true;
            sources.add("ARP");
        }

        // 2. Try `ip neigh show` (rootless)
        if (readIpNeigh(byIp, result.hotspot, false)) {
            gotArpTable = true;
            sources.add("ip neigh");
        }

        // 3. If root is confirmed & allowed, read full neighbor table via su
        if (!gotArpTable && allowRootShell) {
            if (readIpNeigh(byIp, result.hotspot, true)) {
                gotArpTable = true;
                sources.add("Root");
            } else if (readProcArpViaRoot(byIp, result.hotspot)) {
                gotArpTable = true;
                sources.add("Root ARP");
            }
        }

        // 4. Always run active discovery when hotspot is active on a subnet
        //    (Crucial on Android 10-16 non-root where ARP/neigh are blocked!)
        if (result.hotspot.active && !result.hotspot.subnetPrefix.isEmpty()) {
            boolean needFullSubnet = !gotArpTable || byIp.isEmpty();

            if (needFullSubnet) {
                ExecutorService parallel = Executors.newFixedThreadPool(3);
                Future<?> ssdpTask = parallel.submit(() -> discoverSsdp(result.hotspot, byIp));
                Future<?> mdnsTask = parallel.submit(() -> discoverMdns(result.hotspot, byIp));
                Future<?> probeTask = parallel.submit(() -> probeSubnet(result.hotspot, byIp));

                parallel.shutdown();
                try {
                    parallel.awaitTermination(6, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    parallel.shutdownNow();
                }
                ssdpTask.cancel(true);
                mdnsTask.cancel(true);
                probeTask.cancel(true);

                // Re-try ip neigh right after probes populated kernel neighbor cache
                if (readIpNeigh(byIp, result.hotspot, allowRootShell)) {
                    gotArpTable = true;
                }
                sources.add("Active Scan");
            } else {
                // Still run quick SSDP + latency refresh for nicer names & live RTT
                discoverSsdp(result.hotspot, byIp);
                measureLatencies(new ArrayList<>(byIp.values()));
            }

            // 5. Enrich discovered hosts with NetBIOS hostname (finds Windows PCs like Lenovo-*)
            enrichNetBiosNames(new ArrayList<>(byIp.values()));
        }

        // 6. Enrich vendor, fallback reverse DNS hostname, saved nicknames/notes/trust/block flags
        boolean anyMissingMac = false;
        long now = System.currentTimeMillis();
        for (ConnectedDevice d : byIp.values()) {
            d.lastSeenMs = now;
            if (d.iface == null || d.iface.isEmpty()) {
                d.iface = result.hotspot.iface;
            }
            if (d.hasValidMac()) {
                d.vendor = VendorLookup.lookup(d.mac);
            } else {
                anyMissingMac = true;
                if (d.vendor == null || d.vendor.isEmpty() || "Unknown Vendor".equals(d.vendor)) {
                    if (d.serviceInfo != null && !d.serviceInfo.isEmpty()) {
                        d.vendor = d.serviceInfo;
                    } else {
                        d.vendor = "MAC Hidden (Android 10+)";
                    }
                }
            }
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
        result.scanSource = sources.isEmpty() ? "None" : String.join(" + ", sources);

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

    /**
     * Checks reachability using ICMP/echo AND TCP connect/RST (ECONNREFUSED proves
     * a real device exists at this IP even when ICMP ping is firewalled).
     */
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
        for (int port : FULL_CHECK_PORTS) {
            int rtt = tcpAliveMs(ip, port, Math.min(timeoutMs, 160));
            if (rtt >= 0) return rtt;
        }
        return -1;
    }

    private static int tcpAliveMs(String ip, int port, int timeoutMs) {
        long t0 = System.nanoTime();
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(ip, port), timeoutMs);
            return (int) Math.max(1, (System.nanoTime() - t0) / 1_000_000L);
        } catch (ConnectException refused) {
            // Receiving TCP RST (ECONNREFUSED) proves an active host responded!
            return (int) Math.max(1, (System.nanoTime() - t0) / 1_000_000L);
        } catch (Exception ignored) {
            return -1;
        }
    }

    private static void probeSubnet(HotspotDetector.HotspotInfo hotspot,
                                    Map<String, ConnectedDevice> out) {
        String prefix = hotspot.subnetPrefix;
        String gatewayIp = hotspot.gatewayIp;
        ExecutorService pool = Executors.newFixedThreadPool(32);
        List<Future<?>> futures = new ArrayList<>();

        for (int i = 1; i <= 254; i++) {
            final String ip = prefix + i;
            if (ip.equals(gatewayIp)) continue;
            futures.add(pool.submit(() -> {
                // Step A: quick TCP connect / RST check (works great on Windows, LG TV, iOS, Android)
                int rtt = -1;
                String method = "";
                for (int port : FAST_PROBE_PORTS) {
                    rtt = tcpAliveMs(ip, port, 170);
                    if (rtt >= 0) {
                        method = "TCP";
                        break;
                    }
                }
                // Step B: fallback ICMP / echo probe
                if (rtt < 0) {
                    long t0 = System.nanoTime();
                    try {
                        InetAddress addr = InetAddress.getByName(ip);
                        if (addr.isReachable(180)) {
                            rtt = (int) Math.max(1, (System.nanoTime() - t0) / 1_000_000L);
                            method = "Ping";
                        }
                    } catch (Exception ignored) {
                    }
                }

                if (rtt >= 0) {
                    final int finalRtt = rtt;
                    final String finalMethod = method;
                    synchronized (out) {
                        ConnectedDevice d = out.get(ip);
                        if (d == null) d = new ConnectedDevice();
                        d.ip = ip;
                        if (d.iface.isEmpty()) d.iface = hotspot.iface;
                        if (d.latencyMs < 0 || finalRtt < d.latencyMs) d.latencyMs = finalRtt;
                        d.online = true;
                        d.state = "ONLINE";
                        if (d.discoveryMethod.isEmpty()) d.discoveryMethod = finalMethod;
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

    /** SSDP M-SEARCH multicast discovery — finds Smart TVs (LG webOS, Samsung, Android TV), speakers, PCs. */
    private static void discoverSsdp(HotspotDetector.HotspotInfo hotspot,
                                     Map<String, ConnectedDevice> out) {
        MulticastSocket socket = null;
        try {
            socket = new MulticastSocket();
            socket.setSoTimeout(400);
            if (!hotspot.iface.isEmpty()) {
                try {
                    NetworkInterface nif = NetworkInterface.getByName(hotspot.iface);
                    if (nif != null) socket.setNetworkInterface(nif);
                } catch (Exception ignored) {
                }
            }
            InetAddress group = InetAddress.getByName("239.255.255.250");
            String msg = "M-SEARCH * HTTP/1.1\r\n"
                    + "HOST: 239.255.255.250:1900\r\n"
                    + "MAN: \"ssdp:discover\"\r\n"
                    + "MX: 1\r\n"
                    + "ST: ssdp:all\r\n\r\n";
            byte[] data = msg.getBytes(StandardCharsets.UTF_8);
            socket.send(new DatagramPacket(data, data.length, group, 1900));
            socket.send(new DatagramPacket(data, data.length, group, 1900));

            byte[] buf = new byte[2048];
            long deadline = System.currentTimeMillis() + 1800L;
            List<String[]> locationsToFetch = new ArrayList<>();

            while (System.currentTimeMillis() < deadline) {
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                try {
                    socket.receive(pkt);
                } catch (Exception timeout) {
                    continue;
                }
                String ip = pkt.getAddress().getHostAddress();
                if (!hotspot.subnetPrefix.isEmpty() && !ip.startsWith(hotspot.subnetPrefix)) continue;
                if (ip.equals(hotspot.gatewayIp)) continue;

                String resp = new String(pkt.getData(), 0, pkt.getLength(), StandardCharsets.UTF_8);
                String server = extractHeader(resp, "SERVER");
                String location = extractHeader(resp, "LOCATION");

                synchronized (out) {
                    ConnectedDevice d = out.get(ip);
                    if (d == null) d = new ConnectedDevice();
                    d.ip = ip;
                    d.iface = hotspot.iface;
                    d.online = true;
                    d.state = "ONLINE";
                    d.discoveryMethod = appendMethod(d.discoveryMethod, "SSDP");
                    if (!server.isEmpty() && d.serviceInfo.isEmpty()) {
                        if (server.toLowerCase(Locale.US).contains("webos")) {
                            d.serviceInfo = "LG webOS Smart TV";
                        } else if (server.toLowerCase(Locale.US).contains("windows")) {
                            d.serviceInfo = "Windows PC";
                        } else {
                            d.serviceInfo = server.length() > 36 ? server.substring(0, 36) : server;
                        }
                    }
                    out.put(ip, d);
                }

                if (!location.isEmpty() && locationsToFetch.size() < 6) {
                    locationsToFetch.add(new String[]{ip, location});
                }
            }

            // Fetch tiny UPnP XML descriptor to extract exact <friendlyName> (e.g. "LGwebOSTV")
            for (String[] pair : locationsToFetch) {
                String ip = pair[0];
                String urlStr = pair[1];
                if (!urlStr.startsWith("http://" + ip)) continue;
                try {
                    fetchUpnpFriendlyName(urlStr, ip, out);
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (socket != null) socket.close();
        }
    }

    private static void fetchUpnpFriendlyName(String urlStr, String ip, Map<String, ConnectedDevice> out) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(450);
        conn.setReadTimeout(500);
        conn.setRequestMethod("GET");
        try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream()))) {
            StringBuilder sb = new StringBuilder();
            String line;
            int total = 0;
            while ((line = br.readLine()) != null && total < 4096) {
                sb.append(line);
                total += line.length();
            }
            String xml = sb.toString();
            String friendly = extractXmlTag(xml, "friendlyName");
            String mfr = extractXmlTag(xml, "manufacturer");
            synchronized (out) {
                ConnectedDevice d = out.get(ip);
                if (d != null) {
                    if (!friendly.isEmpty() && d.hostname.isEmpty()) d.hostname = friendly;
                    if (!mfr.isEmpty()) d.serviceInfo = mfr;
                }
            }
        } finally {
            conn.disconnect();
        }
    }

    /** mDNS multicast query for common local services (finds iPhones, Macs, TVs, Cast devices). */
    private static void discoverMdns(HotspotDetector.HotspotInfo hotspot,
                                     Map<String, ConnectedDevice> out) {
        MulticastSocket socket = null;
        try {
            socket = new MulticastSocket();
            socket.setSoTimeout(400);
            if (!hotspot.iface.isEmpty()) {
                try {
                    NetworkInterface nif = NetworkInterface.getByName(hotspot.iface);
                    if (nif != null) socket.setNetworkInterface(nif);
                } catch (Exception ignored) {
                }
            }
            InetAddress group = InetAddress.getByName("224.0.0.251");
            byte[] q = buildMdnsPtrQuery("_services._dns-sd._udp.local");
            socket.send(new DatagramPacket(q, q.length, group, 5353));

            byte[] buf = new byte[1500];
            long deadline = System.currentTimeMillis() + 1400L;
            while (System.currentTimeMillis() < deadline) {
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                try {
                    socket.receive(pkt);
                } catch (Exception timeout) {
                    continue;
                }
                String ip = pkt.getAddress().getHostAddress();
                if (!hotspot.subnetPrefix.isEmpty() && !ip.startsWith(hotspot.subnetPrefix)) continue;
                if (ip.equals(hotspot.gatewayIp)) continue;

                String asciiHint = extractPrintableHint(pkt.getData(), pkt.getLength());
                synchronized (out) {
                    ConnectedDevice d = out.get(ip);
                    if (d == null) d = new ConnectedDevice();
                    d.ip = ip;
                    d.iface = hotspot.iface;
                    d.online = true;
                    d.state = "ONLINE";
                    d.discoveryMethod = appendMethod(d.discoveryMethod, "mDNS");
                    if (d.hostname.isEmpty() && !asciiHint.isEmpty()) {
                        d.hostname = asciiHint;
                    }
                    out.put(ip, d);
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (socket != null) socket.close();
        }
    }

    /** Sends NetBIOS NBSTAT (UDP 137) to discovered IPs to retrieve Windows PC names like Lenovo-Jitendra. */
    private static void enrichNetBiosNames(List<ConnectedDevice> devices) {
        if (devices.isEmpty()) return;
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(8, devices.size()));
        for (ConnectedDevice d : devices) {
            if (!d.hostname.isEmpty()) continue;
            pool.submit(() -> {
                DatagramSocket s = null;
                try {
                    s = new DatagramSocket();
                    s.setSoTimeout(350);
                    InetAddress target = InetAddress.getByName(d.ip);
                    s.send(new DatagramPacket(NBSTAT_QUERY, NBSTAT_QUERY.length, target, 137));
                    byte[] buf = new byte[1024];
                    DatagramPacket resp = new DatagramPacket(buf, buf.length);
                    s.receive(resp);
                    String name = parseNetBiosName(resp.getData(), resp.getLength());
                    if (!name.isEmpty()) {
                        d.hostname = name;
                        d.discoveryMethod = appendMethod(d.discoveryMethod, "NetBIOS");
                        if (d.serviceInfo.isEmpty()) d.serviceInfo = "Windows / NetBIOS Host";
                    }
                } catch (Exception ignored) {
                } finally {
                    if (s != null) s.close();
                }
            });
        }
        pool.shutdown();
        try {
            pool.awaitTermination(1500, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
            pool.shutdownNow();
        }
    }

    private static String parseNetBiosName(byte[] data, int len) {
        // NBSTAT response: header(12) + name(34) + type/class/ttl/rdlen(10) = 56, then 1 byte count
        if (len < 57 + 18) return "";
        int numNames = data[56] & 0xFF;
        int offset = 57;
        for (int i = 0; i < numNames && offset + 18 <= len; i++) {
            int type = data[offset + 15] & 0xFF;
            int flags = ((data[offset + 16] & 0xFF) << 8) | (data[offset + 17] & 0xFF);
            boolean isGroup = (flags & 0x8000) != 0;
            if (type == 0x00 && !isGroup) {
                String raw = new String(data, offset, 15, StandardCharsets.US_ASCII).trim();
                if (!raw.isEmpty()) return raw;
            }
            offset += 18;
        }
        return "";
    }

    private static byte[] buildMdnsPtrQuery(String domain) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        // DNS header: ID=0, flags=0, QDCOUNT=1
        bos.write(new byte[]{0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0}, 0, 12);
        for (String label : domain.split("\\.")) {
            byte[] b = label.getBytes(StandardCharsets.US_ASCII);
            bos.write(b.length);
            bos.write(b, 0, b.length);
        }
        bos.write(0);
        // QTYPE=PTR(12), QCLASS=IN(1)
        bos.write(new byte[]{0, 12, 0, 1}, 0, 4);
        return bos.toByteArray();
    }

    private static String extractHeader(String resp, String key) {
        Pattern p = Pattern.compile("(?im)^" + Pattern.quote(key) + ":\\s*(.+)$");
        Matcher m = p.matcher(resp);
        return m.find() ? m.group(1).trim() : "";
    }

    private static String extractXmlTag(String xml, String tag) {
        Pattern p = Pattern.compile("(?is)<" + Pattern.quote(tag) + ">\\s*([^<]+?)\\s*</" + Pattern.quote(tag) + ">");
        Matcher m = p.matcher(xml);
        return m.find() ? m.group(1).trim() : "";
    }

    private static String extractPrintableHint(byte[] data, int len) {
        String s = new String(data, 0, len, StandardCharsets.ISO_8859_1);
        Matcher m = Pattern.compile("([A-Za-z][A-Za-z0-9_-]{2,24})\\.local").matcher(s);
        while (m.find()) {
            String candidate = m.group(1);
            if (!candidate.equalsIgnoreCase("_services") && !candidate.equalsIgnoreCase("_udp")
                    && !candidate.equalsIgnoreCase("_tcp")) {
                return candidate;
            }
        }
        return "";
    }

    private static String appendMethod(String existing, String add) {
        if (existing == null || existing.isEmpty()) return add;
        if (existing.contains(add)) return existing;
        return existing + ", " + add;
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

            boolean matchesAp = (!hotspot.iface.isEmpty() && hotspot.iface.equalsIgnoreCase(iface))
                    || HotspotDetector.isApInterfaceName(iface)
                    || (!hotspot.subnetPrefix.isEmpty() && ip.startsWith(hotspot.subnetPrefix));
            if (!matchesAp) continue;

            ConnectedDevice d = out.get(ip);
            if (d == null) d = new ConnectedDevice();
            d.ip = ip;
            d.mac = mac;
            d.iface = iface;
            d.online = true;
            d.state = "0x2".equalsIgnoreCase(flags) ? "REACHABLE" : "ONLINE";
            d.discoveryMethod = appendMethod(d.discoveryMethod, "ARP");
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
                d.discoveryMethod = appendMethod(d.discoveryMethod, "ip neigh");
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

    /** Clearly-labeled sample devices used only when the user explicitly turns on Preview Mode. */
    public static List<ConnectedDevice> getSampleDevices(AppStorage storage) {
        long now = System.currentTimeMillis();
        List<ConnectedDevice> list = new ArrayList<>();

        ConnectedDevice d1 = new ConnectedDevice();
        d1.ip = "192.168.43.104";
        d1.mac = "A4:50:46:2B:91:0F";
        d1.hostname = "Sample-Phone";
        d1.vendor = VendorLookup.lookup(d1.mac);
        d1.iface = "ap0";
        d1.state = "REACHABLE";
        d1.discoveryMethod = "ARP";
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
        d2.hostname = "Sample-Laptop";
        d2.vendor = VendorLookup.lookup(d2.mac);
        d2.iface = "ap0";
        d2.state = "REACHABLE";
        d2.discoveryMethod = "NetBIOS, TCP";
        d2.latencyMs = 6;
        d2.firstSeenMs = now - 54 * 60_000L;
        d2.lastSeenMs = now;
        d2.online = true;
        d2.trusted = true;
        d2.sample = true;
        storage.enrichDevice(d2);
        list.add(d2);

        return list;
    }
}
