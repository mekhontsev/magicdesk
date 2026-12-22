package io.github.mekhontsev.magicdesk;

import android.os.Build;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.security.KeyStore;
import java.security.Security;
import java.util.UUID;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;

/** Conscrypt and Android Keystore must agree on how to sign a TLS handshake. */
public final class McpTlsProbe {
    public static void main(String[] args) throws Exception {
        // app_process starts outside the application bootstrap that installs the provider.
        if (Security.getProvider("AndroidKeyStore") == null) {
            if (Build.VERSION.SDK_INT >= 31) android.security.keystore2.AndroidKeyStoreProvider.install();
            else android.security.keystore.AndroidKeyStoreProvider.install();
        }
        var store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        String alias = "magicdesk.test.tls." + UUID.randomUUID();
        try {
            var phone = McpRemoteIdentity.load(alias);
            var trusted = KeyStore.getInstance(KeyStore.getDefaultType());
            trusted.load(null);
            trusted.setCertificateEntry("phone", store.getCertificate(alias));
            var managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            managers.init(trusted);
            var controller = SSLContext.getInstance("TLS");
            controller.init(null, managers.getTrustManagers(), null);
            handshake(phone.tls, controller);
            if (!phone.fingerprint.equals(McpRemoteIdentity.load(alias).fingerprint))
                throw new AssertionError("Phone identity changed on reload");
        } finally {
            if (store.containsAlias(alias)) store.deleteEntry(alias);
        }
        System.out.println("PASS remote MCP Android Keystore TLS 1.3");
    }

    private static void handshake(SSLContext phone, SSLContext controller) throws Exception {
        var loopback = InetAddress.getByName("127.0.0.1");
        try (var listener = new ServerSocket(0, 1, loopback)) {
            listener.setSoTimeout(5000);
            var client = new FutureTask<Void>(() -> {
                try (var tls = (SSLSocket) controller.getSocketFactory().createSocket(loopback, listener.getLocalPort())) {
                    tls.setSoTimeout(5000);
                    tls.setEnabledProtocols(new String[]{"TLSv1.3"});
                    tls.startHandshake();
                    return null;
                }
            });
            new Thread(client, "McpTlsProbeClient").start();
            try (var connection = listener.accept();
                 var tls = (SSLSocket) phone.getSocketFactory().createSocket(
                         connection, loopback.getHostAddress(), connection.getPort(), true)) {
                tls.setSoTimeout(5000);
                tls.setUseClientMode(false);
                tls.setEnabledProtocols(new String[]{"TLSv1.3"});
                tls.startHandshake();
                client.get(5, TimeUnit.SECONDS);
            }
        }
    }
}
