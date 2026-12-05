package com.gathin.kit;

import android.content.Context;
import android.os.Build;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.muntashirakon.adb.AbsAdbConnectionManager;
import io.github.muntashirakon.adb.AdbStream;
import io.github.muntashirakon.adb.android.AdbMdns;

/**
 * ADB to another TV on the home network ("Add a TV", ShareActivity): this TV, which already has the kit, puts the kit
 * on a new TV and opens it there, so the new TV needs no Downloader, no address and no "unknown apps" permission.
 * Uses this kit's own key (Adb): the new TV asks once "Allow USB debugging?" for it, or pairs with a code.
 */
final class PeerAdb extends AbsAdbConnectionManager {
    private final PrivateKey key;
    private final Certificate certificate;

    PeerAdb(Context context) throws Exception {
        Adb own = Adb.get(context);
        key = own.getPrivateKey();
        certificate = own.getCertificate();
        setApi(Build.VERSION.SDK_INT);
        // Long enough for someone to walk to the other TV and press "Allow".
        setTimeout(120, TimeUnit.SECONDS);
    }

    @Override
    protected PrivateKey getPrivateKey() {
        return key;
    }

    @Override
    protected Certificate getCertificate() {
        return certificate;
    }

    @Override
    protected String getDeviceName() {
        return "Home Kit";
    }

    // ---- finding the new TV ----

    /** A TV found on the network: its address, and the port to use (5555 open, or a "pair with code" window). */
    static final class Found {
        final String host;
        final int port;
        final boolean needsCode;

        Found(String host, int port, boolean needsCode) {
            this.host = host;
            this.port = port;
            this.needsCode = needsCode;
        }
    }

    /**
     * Every other device on this network whose ADB listens on 5555 (on most Google TVs, "USB debugging" alone opens
     * it): a quick knock on each address of the /24, many at a time.
     */
    static List<Found> scan(Context context) {
        String own = Adb.ownAddress(context);
        List<Found> out = Collections.synchronizedList(new ArrayList<>());
        int dot = own.lastIndexOf('.');
        if (dot < 0 || own.startsWith("127.")) return out;
        String prefix = own.substring(0, dot + 1);
        ExecutorService pool = Executors.newFixedThreadPool(48);
        for (int i = 1; i < 255; i++) {
            String host = prefix + i;
            if (host.equals(own)) continue;
            pool.execute(() -> {
                try (Socket s = new Socket()) {
                    s.connect(new InetSocketAddress(host, 5555), 600);
                    out.add(new Found(host, 5555, false));
                } catch (Exception ignored) {
                }
            });
        }
        pool.shutdown();
        try {
            pool.awaitTermination(8, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
        pool.shutdownNow();
        return out;
    }

    /** TVs showing Wireless debugging's "Pair device with pairing code" window now (Android 11 and newer). */
    static List<Found> pairingWindows(Context context, long waitMs) {
        String own = Adb.ownAddress(context);
        List<Found> out = Collections.synchronizedList(new ArrayList<>());
        AdbMdns mdns = new AdbMdns(context, AdbMdns.SERVICE_TYPE_TLS_PAIRING, (host, port) -> {
            if (host == null || port <= 0) return;
            String h = host.getHostAddress();
            if (h == null || h.equals(own)) return;
            synchronized (out) {
                for (Found f : out) if (f.host.equals(h)) return;
                out.add(new Found(h, port, true));
            }
        });
        mdns.start();
        try {
            Thread.sleep(waitMs);
        } catch (InterruptedException ignored) {
        } finally {
            mdns.stop();
        }
        return out;
    }

    /** The Wireless debugging port of one TV (after pairing), or -1. */
    static int tlsPort(Context context, String host, long waitMs) throws InterruptedException {
        AtomicInteger port = new AtomicInteger(-1);
        CountDownLatch done = new CountDownLatch(1);
        AdbMdns mdns = new AdbMdns(context, AdbMdns.SERVICE_TYPE_TLS_CONNECT, (address, p) -> {
            if (address != null && host.equals(address.getHostAddress()) && p > 0) {
                port.set(p);
                done.countDown();
            }
        });
        mdns.start();
        try {
            done.await(waitMs, TimeUnit.MILLISECONDS);
        } finally {
            mdns.stop();
        }
        return port.get();
    }

    // ---- commands ----

    /** One shell command on the other TV, its output; fails after limitMs. */
    String sh(String command, long limitMs) throws Exception {
        AdbStream[] opened = {null};
        Exception[] error = {null};
        Thread open = new Thread(() -> {
            try {
                opened[0] = openStream("shell:" + command);
            } catch (Exception e) {
                error[0] = e;
            }
        }, "peer-open");
        open.setDaemon(true);
        open.start();
        open.join(20_000);
        if (opened[0] == null) throw new IllegalStateException("הטלוויזיה השנייה לא ענתה", error[0]);
        AdbStream running = opened[0];
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Thread reader = new Thread(() -> {
            try (InputStream in = running.openInputStream()) {
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) > 0) {
                    synchronized (out) {
                        out.write(buffer, 0, n);
                    }
                }
            } catch (java.io.IOException ignored) {
            }
        }, "peer-sh");
        reader.setDaemon(true);
        reader.start();
        reader.join(limitMs);
        if (reader.isAlive()) {
            reader.interrupt();
            throw new IllegalStateException("פקודה בטלוויזיה השנייה לא הסתיימה בזמן");
        }
        synchronized (out) {
            return out.toString(StandardCharsets.UTF_8.name()).replace("\r", "").trim();
        }
    }

    interface Progress {
        void at(int percent);
    }

    /** Copies a file to the other TV in base64 pieces (the way Kit.pushBytes does), checking the size at the end. */
    void push(byte[] data, String remote, Progress progress) throws Exception {
        final int piece = 64 * 1024;
        sh("rm -f " + remote + "; : > " + remote, 20_000);
        for (int at = 0; at < data.length; at += piece) {
            int n = Math.min(piece, data.length - at);
            String b64 = android.util.Base64.encodeToString(data, at, n, android.util.Base64.NO_WRAP);
            sh("echo '" + b64 + "' | base64 -d >> " + remote, 30_000);
            progress.at((int) ((long) (at + n) * 100 / data.length));
        }
        String size = sh("stat -c %s " + remote + " 2>/dev/null", 20_000).trim();
        if (!size.equals(String.valueOf(data.length))) {
            throw new IllegalStateException("הקובץ לא הגיע שלם (" + size + " מתוך " + data.length + ")");
        }
    }
}
