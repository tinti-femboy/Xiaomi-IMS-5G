package dev.local.hotelcast;

import java.io.ByteArrayOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One-shot mDNS query for _googlecast._tcp.local, sent from an ephemeral port so
 * responders (the TV itself, or the hotel's mDNS gateway) answer by unicast.
 * Also sent directly to extra hosts (gateway, DNS server), which some hotel
 * casting controllers answer.
 */
final class RawMdns {

    interface Callback {
        void onDevice(String name, String host, int port);

        void onLog(String line);
    }

    private static final String SERVICE = "_googlecast._tcp.local";

    private RawMdns() {
    }

    static void query(List<InetAddress> extraTargets, int listenMs, Callback cb) {
        try (DatagramSocket sock = new DatagramSocket()) {
            sock.setSoTimeout(250);
            byte[] q = buildQuery();
            InetAddress group = InetAddress.getByName("224.0.0.251");
            long end = System.currentTimeMillis() + listenMs;
            long nextSend = 0;
            int sends = 0;
            Map<String, String> ptrToInstance = new HashMap<>();
            Map<String, String> instanceName = new HashMap<>();
            Map<String, String> instanceTarget = new HashMap<>();
            Map<String, Integer> instancePort = new HashMap<>();
            Map<String, String> hostIp = new HashMap<>();
            Map<String, String> instanceFrom = new HashMap<>();
            Set<String> reported = new HashSet<>();
            Set<String> responders = new HashSet<>();
            byte[] buf = new byte[9000];
            while (System.currentTimeMillis() < end) {
                if (sends < 3 && System.currentTimeMillis() >= nextSend) {
                    sock.send(new DatagramPacket(q, q.length, group, 5353));
                    for (InetAddress t : extraTargets) {
                        try {
                            sock.send(new DatagramPacket(q, q.length, t, 5353));
                        } catch (Exception ignored) {
                            // Unreachable target; fine.
                        }
                    }
                    sends++;
                    nextSend = System.currentTimeMillis() + 1000;
                }
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    sock.receive(p);
                } catch (SocketTimeoutException e) {
                    continue;
                }
                String from = p.getAddress().getHostAddress();
                if (responders.add(from)) {
                    cb.onLog("mDNS reply from " + from);
                }
                try {
                    parse(p.getData(), p.getLength(), from, ptrToInstance, instanceName, instanceTarget,
                            instancePort, hostIp, instanceFrom);
                } catch (Exception e) {
                    cb.onLog("mDNS parse error from " + from + ": " + e);
                }
                for (String inst : instanceFrom.keySet()) {
                    String target = instanceTarget.get(inst);
                    String ip = target == null ? null : hostIp.get(target);
                    if (ip == null) {
                        ip = instanceFrom.get(inst); // the responder is probably the TV itself
                    }
                    Integer port = instancePort.get(inst);
                    String name = instanceName.get(inst);
                    if (name == null) {
                        name = inst.replace("." + SERVICE, "");
                    }
                    String key = name + "@" + ip;
                    if (reported.add(key)) {
                        cb.onDevice(name, ip, port == null ? 8009 : port);
                    }
                }
            }
            if (responders.isEmpty()) {
                cb.onLog("mDNS: no replies (multicast blocked or nothing advertised)");
            }
        } catch (Exception e) {
            cb.onLog("mDNS query failed: " + e);
        }
    }

    private static byte[] buildQuery() {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(0);
        o.write(0); // id
        o.write(0);
        o.write(0); // flags
        o.write(0);
        o.write(1); // qdcount
        for (int i = 0; i < 6; i++) {
            o.write(0);
        }
        for (String label : SERVICE.split("\\.")) {
            byte[] b = label.getBytes(StandardCharsets.UTF_8);
            o.write(b.length);
            o.write(b, 0, b.length);
        }
        o.write(0);
        o.write(0);
        o.write(12); // PTR
        o.write(0x80);
        o.write(1); // IN, unicast-response bit
        return o.toByteArray();
    }

    private static int u16(byte[] b, int i) {
        return ((b[i] & 0xFF) << 8) | (b[i + 1] & 0xFF);
    }

    /** Reads a (possibly compressed) DNS name; returns {name, nextOffset}. */
    private static Object[] readName(byte[] b, int len, int off) {
        StringBuilder sb = new StringBuilder();
        int pos = off;
        int next = -1;
        int jumps = 0;
        while (pos < len) {
            int l = b[pos] & 0xFF;
            if (l == 0) {
                pos++;
                break;
            }
            if ((l & 0xC0) == 0xC0) {
                if (next < 0) {
                    next = pos + 2;
                }
                pos = ((l & 0x3F) << 8) | (b[pos + 1] & 0xFF);
                if (++jumps > 20) {
                    break;
                }
                continue;
            }
            if (sb.length() > 0) {
                sb.append('.');
            }
            sb.append(new String(b, pos + 1, l, StandardCharsets.UTF_8));
            pos += 1 + l;
        }
        return new Object[]{sb.toString(), next >= 0 ? next : pos};
    }

    private static void parse(byte[] b, int len, String from, Map<String, String> ptr,
                              Map<String, String> names, Map<String, String> targets,
                              Map<String, Integer> ports, Map<String, String> hostIp,
                              Map<String, String> instFrom) {
        int qd = u16(b, 4);
        int rr = u16(b, 6) + u16(b, 8) + u16(b, 10);
        int pos = 12;
        for (int i = 0; i < qd; i++) {
            pos = (int) readName(b, len, pos)[1] + 4;
        }
        for (int i = 0; i < rr && pos < len; i++) {
            Object[] n = readName(b, len, pos);
            String name = ((String) n[0]).toLowerCase();
            pos = (int) n[1];
            int type = u16(b, pos);
            int rdlen = u16(b, pos + 8);
            int rd = pos + 10;
            if (type == 12) { // PTR
                String inst = ((String) readName(b, len, rd)[0]);
                if (name.equals(SERVICE)) {
                    ptr.put(inst, inst);
                    instFrom.put(inst.toLowerCase(), from);
                }
            } else if (type == 33) { // SRV
                ports.put(name, u16(b, rd + 4));
                targets.put(name, ((String) readName(b, len, rd + 6)[0]).toLowerCase());
                if (name.endsWith(SERVICE)) {
                    instFrom.put(name, from);
                }
            } else if (type == 16) { // TXT
                int t = rd;
                while (t < rd + rdlen) {
                    int l = b[t] & 0xFF;
                    String kv = new String(b, t + 1, l, StandardCharsets.UTF_8);
                    if (kv.startsWith("fn=")) {
                        names.put(name, kv.substring(3));
                    }
                    t += 1 + l;
                }
            } else if (type == 1 && rdlen == 4) { // A
                hostIp.put(name, (b[rd] & 0xFF) + "." + (b[rd + 1] & 0xFF) + "." + (b[rd + 2] & 0xFF) + "."
                        + (b[rd + 3] & 0xFF));
            }
            pos = rd + rdlen;
        }
    }
}
