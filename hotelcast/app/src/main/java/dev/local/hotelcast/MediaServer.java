package dev.local.hotelcast;

import android.content.ContentResolver;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.database.Cursor;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Tiny HTTP server (with Range support) that lets the TV pull a local file from this phone. */
final class MediaServer {

    private static final Pattern RANGE = Pattern.compile("bytes=(\\d*)-(\\d*)");

    private final ContentResolver resolver;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private ServerSocket server;
    private volatile Uri source;
    private volatile String mime = "video/mp4";

    MediaServer(ContentResolver resolver) {
        this.resolver = resolver;
    }

    int start() throws IOException {
        if (server != null) {
            return server.getLocalPort();
        }
        server = new ServerSocket(0);
        Thread t = new Thread(() -> {
            while (!server.isClosed()) {
                try {
                    final Socket s = server.accept();
                    pool.execute(() -> serve(s));
                } catch (IOException e) {
                    return;
                }
            }
        }, "media-accept");
        t.setDaemon(true);
        t.start();
        return server.getLocalPort();
    }

    void setSource(Uri uri, String mimeType) {
        this.source = uri;
        this.mime = mimeType;
    }

    void stop() {
        try {
            if (server != null) {
                server.close();
            }
        } catch (IOException ignored) {
            // Nothing to do.
        }
        server = null;
        pool.shutdownNow();
    }

    private long sizeOf(Uri uri) {
        try (Cursor c = resolver.query(uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) {
                return c.getLong(0);
            }
        } catch (Exception ignored) {
            // Fall through to the descriptor.
        }
        try (ParcelFileDescriptor fd = resolver.openFileDescriptor(uri, "r")) {
            return fd == null ? -1 : fd.getStatSize();
        } catch (Exception e) {
            return -1;
        }
    }

    private void serve(Socket s) {
        try (Socket sock = s) {
            sock.setSoTimeout(30000);
            BufferedReader br = new BufferedReader(
                    new InputStreamReader(sock.getInputStream(), StandardCharsets.ISO_8859_1));
            String request = br.readLine();
            if (request == null) {
                return;
            }
            String rangeHeader = null;
            String line;
            while ((line = br.readLine()) != null && !line.isEmpty()) {
                if (line.toLowerCase(Locale.ROOT).startsWith("range:")) {
                    rangeHeader = line.substring(6).trim();
                }
            }
            boolean head = request.startsWith("HEAD");
            OutputStream out = sock.getOutputStream();
            Uri uri = source;
            if (uri == null) {
                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        .getBytes(StandardCharsets.ISO_8859_1));
                return;
            }
            long size = sizeOf(uri);
            long start = 0;
            long end = size - 1;
            boolean partial = false;
            if (rangeHeader != null && size > 0) {
                Matcher m = RANGE.matcher(rangeHeader);
                if (m.find()) {
                    String a = m.group(1);
                    String b = m.group(2);
                    if (!a.isEmpty()) {
                        start = Long.parseLong(a);
                        if (!b.isEmpty()) {
                            end = Math.min(Long.parseLong(b), size - 1);
                        }
                    } else if (!b.isEmpty()) { // suffix range
                        start = Math.max(0, size - Long.parseLong(b));
                    }
                    partial = true;
                    if (start > end || start >= size) {
                        out.write(("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */" + size
                                + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                                .getBytes(StandardCharsets.ISO_8859_1));
                        return;
                    }
                }
            }
            StringBuilder h = new StringBuilder();
            h.append(partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
            h.append("Content-Type: ").append(mime).append("\r\n");
            h.append("Accept-Ranges: bytes\r\n");
            h.append("Access-Control-Allow-Origin: *\r\n");
            if (size > 0) {
                h.append("Content-Length: ").append(end - start + 1).append("\r\n");
                if (partial) {
                    h.append("Content-Range: bytes ").append(start).append('-').append(end)
                            .append('/').append(size).append("\r\n");
                }
            }
            h.append("Connection: close\r\n\r\n");
            out.write(h.toString().getBytes(StandardCharsets.ISO_8859_1));
            if (head) {
                out.flush();
                return;
            }
            try (ParcelFileDescriptor pfd = resolver.openFileDescriptor(uri, "r")) {
                if (pfd == null) {
                    return;
                }
                FileChannel ch = new FileInputStream(pfd.getFileDescriptor()).getChannel();
                ch.position(start);
                long remaining = size > 0 ? end - start + 1 : Long.MAX_VALUE;
                ByteBuffer buf = ByteBuffer.allocate(64 * 1024);
                while (remaining > 0) {
                    buf.clear();
                    if (remaining < buf.capacity()) {
                        buf.limit((int) remaining);
                    }
                    int n = ch.read(buf);
                    if (n < 0) {
                        break;
                    }
                    out.write(buf.array(), 0, n);
                    remaining -= n;
                }
                out.flush();
            }
        } catch (IOException ignored) {
            // The TV closes connections freely while seeking; that is normal.
        }
    }
}
