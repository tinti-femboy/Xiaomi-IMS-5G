package dev.local.hotelcast;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** Non-blocking TCP connect sweep: many hundreds of probes in flight at once. */
final class PortProbe {

    interface Callback {
        void onOpen(String host);

        void onProgress(int done, int total);
    }

    private PortProbe() {
    }

    static String ipStr(int ip) {
        return ((ip >>> 24) & 0xFF) + "." + ((ip >>> 16) & 0xFF) + "." + ((ip >>> 8) & 0xFF) + "." + (ip & 0xFF);
    }

    private static void close(SocketChannel ch) {
        try {
            ch.close();
        } catch (IOException ignored) {
            // Nothing to do.
        }
    }

    /** Returns the number of hosts with the port open. */
    static int run(List<Integer> hosts, int port, int concurrency, int timeoutMs, AtomicBoolean cancel,
                   Callback cb) throws IOException {
        final int total = hosts.size();
        int next = 0;
        int done = 0;
        int open = 0;
        int lastReported = 0;
        List<SelectionKey> pending = new ArrayList<>();
        try (Selector sel = Selector.open()) {
            while ((next < total || !pending.isEmpty()) && !cancel.get()) {
                long now = System.currentTimeMillis();
                while (next < total && pending.size() < concurrency) {
                    int a = hosts.get(next++);
                    SocketChannel ch = SocketChannel.open();
                    try {
                        ch.configureBlocking(false);
                        InetAddress addr = InetAddress.getByAddress(new byte[]{
                                (byte) (a >>> 24), (byte) (a >>> 16), (byte) (a >>> 8), (byte) a});
                        if (ch.connect(new InetSocketAddress(addr, port))) {
                            open++;
                            cb.onOpen(ipStr(a));
                            close(ch);
                            done++;
                        } else {
                            pending.add(ch.register(sel, SelectionKey.OP_CONNECT,
                                    new long[]{a, now + timeoutMs}));
                        }
                    } catch (IOException e) {
                        close(ch);
                        done++;
                    }
                }
                sel.select(50);
                now = System.currentTimeMillis();
                Iterator<SelectionKey> it = pending.iterator();
                while (it.hasNext()) {
                    SelectionKey k = it.next();
                    SocketChannel ch = (SocketChannel) k.channel();
                    long[] att = (long[]) k.attachment();
                    boolean finished = false;
                    if (k.isValid() && k.isConnectable()) {
                        try {
                            if (ch.finishConnect()) {
                                open++;
                                cb.onOpen(ipStr((int) att[0]));
                            }
                        } catch (IOException e) {
                            // Refused or unreachable.
                        }
                        finished = true;
                    } else if (att[1] < now) {
                        finished = true; // timed out (filtered / nobody there)
                    }
                    if (finished) {
                        k.cancel();
                        close(ch);
                        it.remove();
                        done++;
                    }
                }
                sel.selectedKeys().clear();
                if (done - lastReported >= 512 || done == total) {
                    lastReported = done;
                    cb.onProgress(done, total);
                }
            }
            for (SelectionKey k : pending) {
                k.cancel();
                close((SocketChannel) k.channel());
            }
        }
        return open;
    }
}
