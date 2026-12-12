package dev.local.hotelcast;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Minimal Google Cast (CASTV2) sender that needs no Google Play Services.
 *
 * Talks to the receiver over TLS on port 8009 using length-prefixed protobuf
 * CastMessage frames (encoded by hand), launches the Default Media Receiver and
 * sends LOAD / PLAY / PAUSE / SEEK / volume commands to it.
 */
final class CastClient {

    interface Listener {
        void onConnected(String localIp);

        void onMedia(String state, double position, double duration, String idleReason);

        void onVolume(double level, boolean muted);

        void onMessage(String info);

        void onDisconnected(String why);
    }

    static final String DEFAULT_MEDIA_RECEIVER = "CC1AD845";

    private static final String NS_CONNECTION = "urn:x-cast:com.google.cast.tp.connection";
    private static final String NS_HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat";
    private static final String NS_RECEIVER = "urn:x-cast:com.google.cast.receiver";
    private static final String NS_MEDIA = "urn:x-cast:com.google.cast.media";
    private static final String SENDER = "sender-0";
    private static final String PLATFORM = "receiver-0";

    private final String host;
    private final int port;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService sendExec = Executors.newSingleThreadExecutor();

    private volatile boolean closed;
    private Socket socket;
    private OutputStream out;
    private int requestId = 1;

    private volatile String sessionId;
    private volatile String transportId;
    private volatile int mediaSessionId = -1;
    private String pendingUrl;
    private String pendingMime;
    private double lastDuration;

    CastClient(String host, int port, Listener listener) {
        this.host = host;
        this.port = port;
        this.listener = listener;
    }

    String host() {
        return host;
    }

    boolean isClosed() {
        return closed;
    }

    // ------------------------------------------------------------------ public API

    void connect() {
        Thread t = new Thread(() -> {
            try {
                SSLContext ctx = SSLContext.getInstance("TLS");
                // Cast receivers present self-signed certificates on the LAN.
                ctx.init(null, new TrustManager[]{new X509TrustManager() {
                    @Override
                    public void checkClientTrusted(X509Certificate[] chain, String authType) {
                    }

                    @Override
                    public void checkServerTrusted(X509Certificate[] chain, String authType) {
                    }

                    @Override
                    public X509Certificate[] getAcceptedIssuers() {
                        return new X509Certificate[0];
                    }
                }}, null);
                Socket raw = new Socket();
                raw.connect(new InetSocketAddress(host, port), 8000);
                SSLSocket ssl = (SSLSocket) ctx.getSocketFactory().createSocket(raw, host, port, true);
                ssl.startHandshake();
                socket = ssl;
                out = ssl.getOutputStream();
                DataInputStream in = new DataInputStream(new BufferedInputStream(ssl.getInputStream()));
                final String localIp = raw.getLocalAddress().getHostAddress();

                send(NS_CONNECTION, PLATFORM, "{\"type\":\"CONNECT\"}");
                main.post(() -> listener.onConnected(localIp));
                startHeartbeat();

                while (!closed) {
                    int len = in.readInt();
                    if (len <= 0 || len > (1 << 20)) {
                        throw new java.io.IOException("bad frame length " + len);
                    }
                    byte[] buf = new byte[len];
                    in.readFully(buf);
                    handle(buf);
                }
            } catch (Exception e) {
                if (!closed) {
                    closed = true;
                    final String why = e.getClass().getSimpleName() + ": " + e.getMessage();
                    main.post(() -> listener.onDisconnected(why));
                }
            } finally {
                closeQuietly();
            }
        }, "cast-reader");
        t.setDaemon(true);
        t.start();
    }

    /** Plays a URL on the receiver, launching the Default Media Receiver first if needed. */
    void load(String url, String mime) {
        pendingUrl = url;
        pendingMime = mime;
        if (transportId != null) {
            sendLoad();
        } else {
            JSONObject o = json("type", "LAUNCH");
            put(o, "appId", DEFAULT_MEDIA_RECEIVER);
            put(o, "requestId", nextId());
            send(NS_RECEIVER, PLATFORM, o.toString());
        }
    }

    void play() {
        mediaCommand("PLAY");
    }

    void pause() {
        mediaCommand("PAUSE");
    }

    void stopMedia() {
        mediaCommand("STOP");
    }

    void seek(double seconds) {
        if (mediaSessionId < 0 || transportId == null) {
            return;
        }
        JSONObject o = json("type", "SEEK");
        put(o, "mediaSessionId", mediaSessionId);
        put(o, "currentTime", seconds);
        put(o, "requestId", nextId());
        send(NS_MEDIA, transportId, o.toString());
    }

    void setVolume(double level) {
        JSONObject v = new JSONObject();
        put(v, "level", Math.max(0, Math.min(1, level)));
        JSONObject o = json("type", "SET_VOLUME");
        put(o, "volume", v);
        put(o, "requestId", nextId());
        send(NS_RECEIVER, PLATFORM, o.toString());
    }

    void setMuted(boolean muted) {
        JSONObject v = new JSONObject();
        put(v, "muted", muted);
        JSONObject o = json("type", "SET_VOLUME");
        put(o, "volume", v);
        put(o, "requestId", nextId());
        send(NS_RECEIVER, PLATFORM, o.toString());
    }

    /** Quits the receiver app (the TV goes back to its idle screen). */
    void quitApp() {
        if (sessionId == null) {
            return;
        }
        JSONObject o = json("type", "STOP");
        put(o, "sessionId", sessionId);
        put(o, "requestId", nextId());
        send(NS_RECEIVER, PLATFORM, o.toString());
        resetSession();
    }

    void close() {
        closed = true;
        sendExec.execute(this::closeQuietly);
        sendExec.shutdown();
    }

    // ------------------------------------------------------------------ internals

    private void mediaCommand(String type) {
        if (mediaSessionId < 0 || transportId == null) {
            return;
        }
        JSONObject o = json("type", type);
        put(o, "mediaSessionId", mediaSessionId);
        put(o, "requestId", nextId());
        send(NS_MEDIA, transportId, o.toString());
    }

    private void sendLoad() {
        if (pendingUrl == null || transportId == null || sessionId == null) {
            return;
        }
        JSONObject media = new JSONObject();
        put(media, "contentId", pendingUrl);
        put(media, "streamType", "BUFFERED");
        put(media, "contentType", pendingMime);
        JSONObject o = json("type", "LOAD");
        put(o, "requestId", nextId());
        put(o, "sessionId", sessionId);
        put(o, "media", media);
        put(o, "autoplay", true);
        put(o, "currentTime", 0);
        pendingUrl = null;
        send(NS_MEDIA, transportId, o.toString());
    }

    private void startHeartbeat() {
        Thread t = new Thread(() -> {
            int tick = 0;
            while (!closed) {
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    return;
                }
                tick++;
                if (tick % 5 == 0) {
                    send(NS_HEARTBEAT, PLATFORM, "{\"type\":\"PING\"}");
                }
                if (transportId != null && mediaSessionId >= 0) {
                    JSONObject o = json("type", "GET_STATUS");
                    put(o, "mediaSessionId", mediaSessionId);
                    put(o, "requestId", nextId());
                    send(NS_MEDIA, transportId, o.toString());
                }
            }
        }, "cast-heartbeat");
        t.setDaemon(true);
        t.start();
    }

    private void handle(byte[] frame) {
        String[] m = parseCastMessage(frame); // {src, dst, namespace, payload}
        if (m == null || m[3] == null) {
            return;
        }
        final String ns = m[2];
        try {
            JSONObject j = new JSONObject(m[3]);
            String type = j.optString("type");
            if (NS_HEARTBEAT.equals(ns)) {
                if ("PING".equals(type)) {
                    send(NS_HEARTBEAT, PLATFORM, "{\"type\":\"PONG\"}");
                }
            } else if (NS_CONNECTION.equals(ns)) {
                if ("CLOSE".equals(type)) {
                    closed = true;
                    main.post(() -> listener.onDisconnected("Receiver closed the connection"));
                }
            } else if (NS_RECEIVER.equals(ns)) {
                if ("RECEIVER_STATUS".equals(type)) {
                    onReceiverStatus(j.optJSONObject("status"));
                } else if (type.contains("ERROR") || type.contains("FAILED")) {
                    postInfo("Receiver: " + m[3]);
                }
            } else if (NS_MEDIA.equals(ns)) {
                if ("MEDIA_STATUS".equals(type)) {
                    onMediaStatus(j.optJSONArray("status"));
                } else if (type.startsWith("LOAD_") || type.startsWith("INVALID_")) {
                    postInfo("Receiver rejected the media (" + type + "): " + j.optString("reason", ""));
                }
            }
        } catch (Exception ignored) {
            // Ignore malformed JSON.
        }
    }

    private void onReceiverStatus(JSONObject status) {
        if (status == null) {
            return;
        }
        JSONObject vol = status.optJSONObject("volume");
        if (vol != null) {
            final double level = vol.optDouble("level", 1);
            final boolean muted = vol.optBoolean("muted", false);
            main.post(() -> listener.onVolume(level, muted));
        }
        JSONArray apps = status.optJSONArray("applications");
        JSONObject dmr = null;
        if (apps != null) {
            for (int i = 0; i < apps.length(); i++) {
                JSONObject a = apps.optJSONObject(i);
                if (a != null && DEFAULT_MEDIA_RECEIVER.equals(a.optString("appId"))) {
                    dmr = a;
                }
            }
        }
        if (dmr == null) {
            if (sessionId != null) {
                resetSession();
                main.post(() -> listener.onMedia("IDLE", 0, 0, "APP_CLOSED"));
            }
            return;
        }
        String newTransport = dmr.optString("transportId", null);
        sessionId = dmr.optString("sessionId", null);
        if (newTransport != null && !newTransport.equals(transportId)) {
            transportId = newTransport;
            send(NS_CONNECTION, newTransport, "{\"type\":\"CONNECT\"}");
        }
        if (pendingUrl != null) {
            sendLoad();
        }
    }

    private void onMediaStatus(JSONArray arr) {
        if (arr == null || arr.length() == 0) {
            return;
        }
        JSONObject s = arr.optJSONObject(0);
        if (s == null) {
            return;
        }
        mediaSessionId = s.optInt("mediaSessionId", mediaSessionId);
        JSONObject media = s.optJSONObject("media");
        if (media != null && media.has("duration")) {
            lastDuration = media.optDouble("duration", lastDuration);
        }
        final String state = s.optString("playerState", "IDLE");
        final double pos = s.optDouble("currentTime", 0);
        final double dur = lastDuration;
        final String idle = s.optString("idleReason", "");
        main.post(() -> listener.onMedia(state, pos, dur, idle));
    }

    private void resetSession() {
        sessionId = null;
        transportId = null;
        mediaSessionId = -1;
        lastDuration = 0;
    }

    private void postInfo(final String s) {
        main.post(() -> listener.onMessage(s));
    }

    private synchronized int nextId() {
        return requestId++;
    }

    private void send(final String ns, final String dst, final String payload) {
        if (sendExec.isShutdown()) {
            return;
        }
        sendExec.execute(() -> {
            try {
                if (out == null || closed) {
                    return;
                }
                byte[] msg = encodeCastMessage(dst, ns, payload);
                ByteArrayOutputStream bo = new ByteArrayOutputStream(msg.length + 4);
                new DataOutputStream(bo).writeInt(msg.length);
                bo.write(msg);
                out.write(bo.toByteArray());
                out.flush();
            } catch (Exception e) {
                if (!closed) {
                    closed = true;
                    final String why = "Send failed: " + e.getMessage();
                    main.post(() -> listener.onDisconnected(why));
                }
            }
        });
    }

    private void closeQuietly() {
        try {
            if (socket != null) {
                socket.close();
            }
        } catch (Exception ignored) {
            // Nothing to do.
        }
    }

    // ------------------------------------------------------------------ protobuf (CastMessage)

    private static byte[] encodeCastMessage(String dst, String ns, String payload) throws java.io.IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(0x08);
        o.write(0); // protocol_version = CASTV2_1_0
        writeString(o, 0x12, SENDER);
        writeString(o, 0x1A, dst);
        writeString(o, 0x22, ns);
        o.write(0x28);
        o.write(0); // payload_type = STRING
        writeString(o, 0x32, payload);
        return o.toByteArray();
    }

    private static void writeString(ByteArrayOutputStream o, int tag, String s) throws java.io.IOException {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        o.write(tag);
        long v = b.length;
        while (v >= 0x80) {
            o.write((int) ((v & 0x7F) | 0x80));
            v >>>= 7;
        }
        o.write((int) v);
        o.write(b);
    }

    private static String[] parseCastMessage(byte[] b) {
        String[] r = new String[4];
        int[] p = {0};
        while (p[0] < b.length) {
            long tag = readVarint(b, p);
            int field = (int) (tag >>> 3);
            int wire = (int) (tag & 7);
            if (wire == 0) {
                readVarint(b, p);
            } else if (wire == 2) {
                int len = (int) readVarint(b, p);
                if (len < 0 || p[0] + len > b.length) {
                    return null;
                }
                if (field == 2) {
                    r[0] = new String(b, p[0], len, StandardCharsets.UTF_8);
                } else if (field == 3) {
                    r[1] = new String(b, p[0], len, StandardCharsets.UTF_8);
                } else if (field == 4) {
                    r[2] = new String(b, p[0], len, StandardCharsets.UTF_8);
                } else if (field == 6) {
                    r[3] = new String(b, p[0], len, StandardCharsets.UTF_8);
                }
                p[0] += len;
            } else {
                return null;
            }
        }
        return r;
    }

    private static long readVarint(byte[] b, int[] p) {
        long v = 0;
        int shift = 0;
        while (p[0] < b.length) {
            int x = b[p[0]++] & 0xFF;
            v |= (long) (x & 0x7F) << shift;
            if ((x & 0x80) == 0) {
                break;
            }
            shift += 7;
        }
        return v;
    }

    // ------------------------------------------------------------------ json helpers

    private static JSONObject json(String k, Object v) {
        JSONObject o = new JSONObject();
        put(o, k, v);
        return o;
    }

    private static void put(JSONObject o, String k, Object v) {
        try {
            o.put(k, v);
        } catch (Exception ignored) {
            // Keys are constants; cannot fail.
        }
    }
}
