package dev.local.hotelcast;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Uri;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.database.Cursor;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;

import java.net.Inet4Address;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Map;

public class MainActivity extends Activity implements CastClient.Listener {

    private static final int REQ_PICK = 1;

    private static final class Device {
        final String name;
        final String host;
        final int port;

        Device(String name, String host, int port) {
            this.name = name;
            this.host = host;
            this.port = port;
        }

        @Override
        public String toString() {
            return name + "  (" + host + ")";
        }
    }

    private final ArrayList<Device> devices = new ArrayList<>();
    private ArrayAdapter<Device> adapter;
    private Spinner deviceSpinner;
    private EditText manualIp;
    private EditText urlField;
    private TextView fileLabel;
    private TextView status;
    private TextView position;
    private SeekBar seekBar;
    private SeekBar volumeBar;
    private Button playPause;
    private Button muteBtn;

    private NsdManager nsd;
    private NsdManager.DiscoveryListener discovery;
    private final ArrayDeque<NsdServiceInfo> resolveQueue = new ArrayDeque<>();
    private boolean resolving;
    private WifiManager.WifiLock wifiLock;
    private WifiManager.MulticastLock multicastLock;

    private CastClient client;
    private MediaServer mediaServer;
    private Uri pickedUri;
    private String pickedMime;
    private String pickedName;

    private boolean playing;
    private boolean muted;
    private boolean userSeeking;
    private double duration;

    private Runnable afterConnect;

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        buildUi();
        nsd = (NsdManager) getSystemService(Context.NSD_SERVICE);
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        multicastLock = wm.createMulticastLock("hotelcast-mdns");
        multicastLock.setReferenceCounted(false);
        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "hotelcast");
        startScan();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        stopScan();
        disconnect();
        if (mediaServer != null) {
            mediaServer.stop();
        }
        if (wifiLock.isHeld()) {
            wifiLock.release();
        }
    }

    // ------------------------------------------------------------------ UI

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private Button button(String label, View.OnClickListener l) {
        Button btn = new Button(this);
        btn.setText(label);
        btn.setAllCaps(false);
        btn.setOnClickListener(l);
        return btn;
    }

    private TextView heading(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(16);
        t.setPadding(0, dp(16), 0, dp(4));
        t.setTypeface(null, android.graphics.Typeface.BOLD);
        return t;
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(24), dp(16), dp(24));

        TextView title = new TextView(this);
        title.setText("HotelCast");
        title.setTextSize(26);
        root.addView(title);
        TextView sub = new TextView(this);
        sub.setText("Cast video and sound to a Chromecast TV without Google services");
        root.addView(sub);

        root.addView(heading("1. TV"));
        deviceSpinner = new Spinner(this);
        adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, devices);
        deviceSpinner.setAdapter(adapter);
        root.addView(deviceSpinner);
        root.addView(button("Scan for TVs", v -> startScan()));
        manualIp = new EditText(this);
        manualIp.setHint("or enter the TV's IP address");
        manualIp.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        manualIp.setSingleLine(true);
        root.addView(manualIp);

        root.addView(heading("2. Video"));
        urlField = new EditText(this);
        urlField.setHint("Direct video URL (https://.../video.mp4 or .m3u8)");
        urlField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        urlField.setSingleLine(true);
        root.addView(urlField);
        root.addView(button("Cast this URL", v -> castUrl()));
        root.addView(button("Pick a video/audio file from this phone", v -> pickFile()));
        fileLabel = new TextView(this);
        root.addView(fileLabel);

        root.addView(heading("3. Controls"));
        status = new TextView(this);
        status.setText("Not connected");
        root.addView(status);

        seekBar = new SeekBar(this);
        seekBar.setMax(0);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) {
                    position.setText(fmt(p) + " / " + fmt(duration));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
                userSeeking = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                userSeeking = false;
                if (client != null) {
                    client.seek(s.getProgress());
                }
            }
        });
        root.addView(seekBar);
        position = new TextView(this);
        position.setText("00:00 / 00:00");
        root.addView(position);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        playPause = button("Pause", v -> {
            if (client == null) {
                return;
            }
            if (playing) {
                client.pause();
            } else {
                client.play();
            }
        });
        row.addView(playPause, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(button("Stop", v -> {
            if (client != null) {
                client.stopMedia();
            }
        }), new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(button("Quit TV app", v -> {
            if (client != null) {
                client.quitApp();
            }
        }), new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(row);

        root.addView(heading("TV volume"));
        volumeBar = new SeekBar(this);
        volumeBar.setMax(100);
        volumeBar.setProgress(50);
        volumeBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser && client != null) {
                    client.setVolume(p / 100.0);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
            }
        });
        root.addView(volumeBar);
        muteBtn = button("Mute", v -> {
            if (client != null) {
                client.setMuted(!muted);
            }
        });
        root.addView(muteBtn);

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);
    }

    private static String fmt(double secs) {
        int s = (int) Math.max(0, secs);
        if (s >= 3600) {
            return String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60);
        }
        return String.format(Locale.US, "%02d:%02d", s / 60, s % 60);
    }

    private void setStatus(String s) {
        status.setText(s);
    }

    // ------------------------------------------------------------------ discovery (mDNS)

    private void addDevice(Device d) {
        for (int i = 0; i < devices.size(); i++) {
            if (devices.get(i).host.equals(d.host)) {
                if (d.name.indexOf("Cast device") != 0 && devices.get(i).name.indexOf("Cast device") == 0) {
                    devices.set(i, d);
                    adapter.notifyDataSetChanged();
                }
                return;
            }
        }
        devices.add(d);
        adapter.notifyDataSetChanged();
        setStatus("Found " + devices.size() + " TV(s)");
    }

    private int scanGeneration;
    private ExecutorService scanPool;

    /** Fallback discovery: probe every address in the local subnet for an open Cast port (8009). */
    private void scanSubnet() {
        final int gen = ++scanGeneration;
        if (scanPool != null) {
            scanPool.shutdownNow();
        }
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        LinkProperties lp = cm.getLinkProperties(cm.getActiveNetwork());
        int ip = 0;
        int prefix = 24;
        if (lp != null) {
            for (LinkAddress la : lp.getLinkAddresses()) {
                if (la.getAddress() instanceof Inet4Address) {
                    byte[] a = la.getAddress().getAddress();
                    ip = ((a[0] & 0xFF) << 24) | ((a[1] & 0xFF) << 16) | ((a[2] & 0xFF) << 8) | (a[3] & 0xFF);
                    prefix = la.getPrefixLength();
                }
            }
        }
        if (ip == 0) {
            setStatus("No Wi-Fi IPv4 address found. Are you connected to the hotel Wi-Fi?");
            return;
        }
        if (prefix < 22) {
            prefix = 22; // cap the sweep at ~1000 addresses around the phone
        }
        if (prefix > 24) {
            prefix = 24;
        }
        final int mask = prefix == 0 ? 0 : (-1 << (32 - prefix));
        final int first = (ip & mask) + 1;
        final int last = (ip & mask) + (~mask) - 1;
        final String phone = ipStr(ip) + "/" + prefix;
        final int total = last - first + 1;
        final AtomicInteger done = new AtomicInteger();
        final AtomicInteger found = new AtomicInteger();
        final ExecutorService pool = Executors.newFixedThreadPool(64);
        scanPool = pool;
        setStatus("Phone " + phone + " - probing " + total + " addresses…");
        for (int a = first; a <= last; a++) {
            final int addr = a;
            if (addr == ip) {
                done.incrementAndGet();
                continue;
            }
            pool.execute(() -> {
                String host = ipStr(addr);
                boolean open = false;
                try (Socket sk = new Socket()) {
                    sk.connect(new InetSocketAddress(host, 8009), 600);
                    open = true;
                } catch (Exception ignored) {
                    // Closed or filtered.
                }
                final String name = open ? friendlyName(host) : null;
                int n = done.incrementAndGet();
                if (open) {
                    found.incrementAndGet();
                }
                runOnUiThread(() -> {
                    if (gen != scanGeneration) {
                        return;
                    }
                    if (name != null) {
                        addDevice(new Device(name, host, 8009));
                    }
                    if (n >= total && devices.isEmpty()) {
                        setStatus("No TV found on " + phone + ". The hotel network may hide TVs from guests; "
                                + "try the TV's IP address (often shown in the TV's cast/settings screen).");
                    }
                });
            });
        }
    }

    private static String ipStr(int ip) {
        return ((ip >>> 24) & 0xFF) + "." + ((ip >>> 16) & 0xFF) + "." + ((ip >>> 8) & 0xFF) + "." + (ip & 0xFF);
    }

    /** Asks the Chromecast's plain-HTTP info endpoint for its name; falls back to a generic label. */
    private static String friendlyName(String host) {
        try (Socket sk = new Socket()) {
            sk.connect(new InetSocketAddress(host, 8008), 800);
            sk.setSoTimeout(1500);
            sk.getOutputStream().write(("GET /setup/eureka_info?params=name HTTP/1.0\r\nHost: " + host
                    + "\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[2048];
            int n;
            while ((n = sk.getInputStream().read(buf)) > 0 && bo.size() < 16384) {
                bo.write(buf, 0, n);
            }
            String body = bo.toString("UTF-8");
            int i = body.indexOf("\"name\":\"");
            if (i >= 0) {
                int e = body.indexOf('"', i + 8);
                if (e > i) {
                    return body.substring(i + 8, e);
                }
            }
        } catch (Exception ignored) {
            // Fall through.
        }
        return "Cast device";
    }

    private void startScan() {
        stopScan();
        devices.clear();
        adapter.notifyDataSetChanged();
        resolveQueue.clear();
        resolving = false;
        multicastLock.acquire();
        discovery = new NsdManager.DiscoveryListener() {
            @Override
            public void onStartDiscoveryFailed(String type, int err) {
                runOnUiThread(() -> setStatus("Scan failed (" + err + "). Enter the TV IP instead."));
            }

            @Override
            public void onStopDiscoveryFailed(String type, int err) {
            }

            @Override
            public void onDiscoveryStarted(String type) {
                // Status is set by the subnet scan, which starts right after this call.
            }

            @Override
            public void onDiscoveryStopped(String type) {
            }

            @Override
            public void onServiceFound(NsdServiceInfo info) {
                runOnUiThread(() -> {
                    resolveQueue.add(info);
                    resolveNext();
                });
            }

            @Override
            public void onServiceLost(NsdServiceInfo info) {
                runOnUiThread(() -> {
                    for (int i = devices.size() - 1; i >= 0; i--) {
                        if (devices.get(i).name.equals(info.getServiceName())) {
                            devices.remove(i);
                        }
                    }
                    adapter.notifyDataSetChanged();
                });
            }
        };
        try {
            nsd.discoverServices("_googlecast._tcp", NsdManager.PROTOCOL_DNS_SD, discovery);
        } catch (Exception e) {
            setStatus("Scan failed: " + e.getMessage());
        }
        scanSubnet();
    }

    private void stopScan() {
        if (discovery != null) {
            try {
                nsd.stopServiceDiscovery(discovery);
            } catch (Exception ignored) {
                // Already stopped.
            }
            discovery = null;
        }
        if (multicastLock != null && multicastLock.isHeld()) {
            multicastLock.release();
        }
    }

    @SuppressWarnings("deprecation")
    private void resolveNext() {
        if (resolving || resolveQueue.isEmpty()) {
            return;
        }
        resolving = true;
        NsdServiceInfo info = resolveQueue.poll();
        try {
            nsd.resolveService(info, new NsdManager.ResolveListener() {
                @Override
                public void onResolveFailed(NsdServiceInfo i, int err) {
                    runOnUiThread(() -> {
                        resolving = false;
                        resolveNext();
                    });
                }

                @Override
                public void onServiceResolved(NsdServiceInfo i) {
                    String name = i.getServiceName();
                    Map<String, byte[]> attrs = i.getAttributes();
                    if (attrs != null && attrs.get("fn") != null) {
                        name = new String(attrs.get("fn"), java.nio.charset.StandardCharsets.UTF_8);
                    }
                    final Device d = new Device(name, i.getHost().getHostAddress(), i.getPort() > 0 ? i.getPort() : 8009);
                    runOnUiThread(() -> {
                        addDevice(d);
                        resolving = false;
                        resolveNext();
                    });
                }
            });
        } catch (Exception e) {
            resolving = false;
        }
    }

    // ------------------------------------------------------------------ casting

    private String chooseHost() {
        String manual = manualIp.getText().toString().trim();
        if (!manual.isEmpty()) {
            return manual;
        }
        Object sel = deviceSpinner.getSelectedItem();
        return sel == null ? null : ((Device) sel).host;
    }

    private void withConnection(Runnable action) {
        String host = chooseHost();
        if (host == null) {
            setStatus("Pick a TV or enter its IP address first");
            return;
        }
        if (client != null && !client.isClosed() && client.host().equals(host)) {
            action.run();
            return;
        }
        disconnect();
        setStatus("Connecting to " + host + "…");
        afterConnect = action;
        client = new CastClient(host, 8009, this);
        client.connect();
    }

    private void disconnect() {
        if (client != null) {
            client.close();
            client = null;
        }
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void castUrl() {
        final String url = urlField.getText().toString().trim();
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            setStatus("Enter a full http(s) video URL");
            return;
        }
        final String mime = mimeForName(url);
        withConnection(() -> {
            setStatus("Starting…");
            client.load(url, mime);
        });
    }

    private void pickFile() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"video/*", "audio/*"});
        startActivityForResult(i, REQ_PICK);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_PICK || res != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        pickedUri = data.getData();
        String type = getContentResolver().getType(pickedUri);
        pickedName = displayName(pickedUri);
        pickedMime = (type != null && !type.equals("application/octet-stream")) ? type : mimeForName(pickedName);
        fileLabel.setText("File: " + pickedName);
        castLocalFile();
    }

    private void castLocalFile() {
        if (pickedUri == null) {
            return;
        }
        withConnection(() -> {
            try {
                if (mediaServer == null) {
                    mediaServer = new MediaServer(getContentResolver());
                }
                int port = mediaServer.start();
                mediaServer.setSource(pickedUri, pickedMime);
                String ip = localIp;
                if (ip == null) {
                    setStatus("Could not determine this phone's IP address");
                    return;
                }
                if (!wifiLock.isHeld()) {
                    wifiLock.acquire();
                }
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                setStatus("Serving " + pickedName + " to the TV…");
                client.load("http://" + ip + ":" + port + "/media", pickedMime);
            } catch (Exception e) {
                setStatus("Could not start file server: " + e.getMessage());
            }
        });
    }

    private String displayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                return c.getString(0);
            }
        } catch (Exception ignored) {
            // Use the last path segment.
        }
        String p = uri.getLastPathSegment();
        return p == null ? "video" : p;
    }

    private static String mimeForName(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        int q = n.indexOf('?');
        if (q >= 0) {
            n = n.substring(0, q);
        }
        if (n.endsWith(".m3u8")) {
            return "application/x-mpegURL";
        } else if (n.endsWith(".mpd")) {
            return "application/dash+xml";
        } else if (n.endsWith(".webm")) {
            return "video/webm";
        } else if (n.endsWith(".mkv")) {
            return "video/x-matroska";
        } else if (n.endsWith(".mp3")) {
            return "audio/mpeg";
        } else if (n.endsWith(".m4a") || n.endsWith(".aac")) {
            return "audio/mp4";
        } else if (n.endsWith(".ogg") || n.endsWith(".opus")) {
            return "audio/ogg";
        } else if (n.endsWith(".flac")) {
            return "audio/flac";
        }
        return "video/mp4";
    }

    // ------------------------------------------------------------------ CastClient.Listener

    private volatile String localIp;

    @Override
    public void onConnected(String ip) {
        localIp = ip;
        setStatus("Connected to " + client.host());
        if (afterConnect != null) {
            Runnable r = afterConnect;
            afterConnect = null;
            r.run();
        }
    }

    @Override
    public void onMedia(String state, double pos, double dur, String idleReason) {
        duration = dur;
        playing = "PLAYING".equals(state) || "BUFFERING".equals(state);
        playPause.setText(playing ? "Pause" : "Play");
        String s = state;
        if ("IDLE".equals(state) && !idleReason.isEmpty()) {
            s = "Stopped (" + idleReason.toLowerCase(Locale.ROOT) + ")";
        }
        setStatus(s);
        seekBar.setMax((int) dur);
        if (!userSeeking) {
            seekBar.setProgress((int) pos);
            position.setText(fmt(pos) + " / " + fmt(dur));
        }
        if ("IDLE".equals(state)) {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    @Override
    public void onVolume(double level, boolean m) {
        muted = m;
        muteBtn.setText(m ? "Unmute" : "Mute");
        volumeBar.setProgress((int) Math.round(level * 100));
    }

    @Override
    public void onMessage(String info) {
        setStatus(info);
    }

    @Override
    public void onDisconnected(String why) {
        setStatus("Disconnected: " + why);
        client = null;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
}
