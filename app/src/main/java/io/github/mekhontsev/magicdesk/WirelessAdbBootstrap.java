package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import io.github.muntashirakon.adb.AdbConnection;
import io.github.muntashirakon.adb.PairingConnectionCtx;

/** An Android-authorized ADB client confined to the local device and the service bootstrap. */
final class WirelessAdbBootstrap {
    private static final String LOOPBACK = "127.0.0.1";
    private static final String KEY_ALIAS = "magicdesk-wireless-adb-client";
    private static final String TLS_PAIRING = "_adb-tls-pairing._tcp";
    private static final String TLS_CONNECT = "_adb-tls-connect._tcp";

    private WirelessAdbBootstrap() {}

    static boolean isPaired(Context context) {
        return context.getSharedPreferences("wireless_adb", Context.MODE_PRIVATE)
                .getBoolean("paired", false);
    }

    static boolean validCode(String code) {
        return code != null && code.matches("[0-9]{6}");
    }

    static void pair(Context context, String code) throws Exception {
        if (!validCode(code)) throw new IllegalArgumentException("Invalid wireless ADB pairing code");
        final var identity = identity(true);
        final int port = discover(context, TLS_PAIRING);
        final byte[] password = code.getBytes(StandardCharsets.US_ASCII);
        try (var pairing = new PairingConnectionCtx(LOOPBACK, port, password,
                identity.key(), identity.certificate(), "MagicDesk")) {
            pairing.start();
            context.getSharedPreferences("wireless_adb", Context.MODE_PRIVATE)
                    .edit().putBoolean("paired", true).apply();
        } finally {
            Arrays.fill(password, (byte) 0);
        }
    }

    /**
     * Run the bootstrap script through the local daemon. {@code cancel} receives the open
     * connection so the caller's deadline can close it; closing is what unblocks stream reads.
     */
    static void start(Context context, String script, java.util.function.Consumer<java.io.Closeable> cancel)
            throws Exception {
        final var identity = identity(false);
        final int port = discover(context, TLS_CONNECT);
        try (var connection = new AdbConnection.Builder(LOOPBACK, port)
                .setPrivateKey(identity.key()).setCertificate(identity.certificate())
                .setDeviceName("MagicDesk").setApi(android.os.Build.VERSION.SDK_INT).build()) {
            cancel.accept(connection);
            if (!connection.connect(8, TimeUnit.SECONDS, true)) {
                throw new IOException("Wireless ADB connection timed out");
            }
            try (var stream = connection.open("shell:" + script);
                 var output = new BufferedReader(new InputStreamReader(
                         stream.openInputStream(), StandardCharsets.UTF_8))) {
                if (!confirmed(output.lines().limit(64).toList())) {
                    throw new IOException("Wireless ADB did not confirm the Shell startup");
                }
            }
        }
    }

    /** The legacy shell protocol merges stderr, so diagnostics may precede the content-call result. */
    static boolean confirmed(java.util.List<String> lines) {
        for (String line : lines) if (line.startsWith("Result: Bundle[")) return true;
        return false;
    }

    private record Identity(PrivateKey key, Certificate certificate) {}

    private static synchronized Identity identity(boolean create)
            throws GeneralSecurityException, IOException {
        final var store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (create && !store.containsAlias(KEY_ALIAS)) {
            final var generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore");
            generator.initialize(new KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setKeySize(2048)
                    // Conscrypt delegates its padded TLS signature to Keystore as a raw RSA signing operation.
                    .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256,
                            KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1,
                            KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                    .build());
            generator.generateKeyPair();
        }
        if (!(store.getEntry(KEY_ALIAS, null) instanceof KeyStore.PrivateKeyEntry entry)) {
            throw new GeneralSecurityException("Pair MagicDesk with Android wireless debugging first");
        }
        return new Identity(entry.getPrivateKey(), entry.getCertificate());
    }

    private static int discover(Context context, String type)
            throws IOException, InterruptedException {
        final NsdManager nsd = context.getSystemService(NsdManager.class);
        if (nsd == null) throw new IOException("Android network service discovery is unavailable");
        final var result = new CompletableFuture<Integer>();
        final var listener = new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String serviceType) {}
            @Override public void onDiscoveryStopped(String serviceType) {}
            @Override public void onStopDiscoveryFailed(String serviceType, int errorCode) {}
            @Override public void onServiceLost(NsdServiceInfo service) {}
            @Override public void onStartDiscoveryFailed(String serviceType, int errorCode) {
                result.completeExceptionally(new IOException("Wireless ADB discovery failed: " + errorCode));
            }
            @Override public void onServiceFound(NsdServiceInfo service) {
                if (result.isDone()) return;
                nsd.resolveService(service, new NsdManager.ResolveListener() {
                    @Override public void onResolveFailed(NsdServiceInfo service, int errorCode) {}
                    @Override public void onServiceResolved(NsdServiceInfo service) {
                        final int port = service.getPort();
                        if (!result.isDone() && port > 0 && port <= 65535 && isLocal(service)
                                && (!TLS_CONNECT.equals(type) || hasLocalListener(port))) {
                            result.complete(port);
                        }
                    }
                });
            }
        };
        nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener);
        try {
            // EVENT_WAIT: local DNS-SD resolution supplies the port; an absent service fails this attempt.
            return result.get(7, TimeUnit.SECONDS);
        } catch (TimeoutException error) {
            throw new IOException("Android did not advertise the local wireless debugging port", error);
        } catch (ExecutionException error) {
            throw new IOException(error.getCause().getMessage(), error.getCause());
        } finally {
            result.cancel(false);
            try { nsd.stopServiceDiscovery(listener); }
            catch (IllegalArgumentException ignored) { /* Android already stopped discovery. */ }
        }
    }

    private static boolean hasLocalListener(int port) {
        // Android's DNS-SD cache can retain an old connect port after adbd starts a new listener.
        try (var socket = new Socket()) {
            socket.connect(new InetSocketAddress(LOOPBACK, port), 300);
            return true;
        } catch (IOException ignored) {
            return false;
        }
    }

    private static boolean isLocal(NsdServiceInfo service) {
        try {
            for (var address : service.getHostAddresses()) {
                if (address.isLoopbackAddress() || NetworkInterface.getByInetAddress(address) != null) return true;
            }
        } catch (SocketException ignored) { /* Ignore records that cannot be identified as local. */ }
        return false;
    }
}
