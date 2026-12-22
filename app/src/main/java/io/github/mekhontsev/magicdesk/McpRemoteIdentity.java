package io.github.mekhontsev.magicdesk;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.net.Socket;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.X509ExtendedKeyManager;

/** Supply only the remote MCP identity, never an APK signer or another keystore alias. */
final class McpRemoteIdentity extends X509ExtendedKeyManager {
    private static final String ALIAS = "magicdesk.mcp.remote.tls";
    private final PrivateKey key;
    private final X509Certificate certificate;
    final SSLContext tls;
    final String fingerprint;

    static McpRemoteIdentity load() throws Exception {
        return load(ALIAS);
    }

    static synchronized McpRemoteIdentity load(String alias) throws Exception {
        var store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (!store.containsAlias(alias)) {
            var generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
            generator.initialize(new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                    // Conscrypt signs a precomputed TLS digest. SHA-256 also permits the self-signed certificate.
                    .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256).build());
            generator.generateKeyPair();
        }
        return new McpRemoteIdentity((PrivateKey) store.getKey(alias, null),
                (X509Certificate) store.getCertificate(alias));
    }

    McpRemoteIdentity(PrivateKey key, X509Certificate certificate) throws Exception {
        this.key = java.util.Objects.requireNonNull(key);
        this.certificate = certificate;
        fingerprint = Hex.encode(MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded()));
        tls = SSLContext.getInstance("TLS");
        tls.init(new KeyManager[]{this}, null, null);
    }

    @Override public String chooseServerAlias(String type, Principal[] issuers, Socket socket) {
        return "EC".equals(type) ? ALIAS : null;
    }
    @Override public String[] getServerAliases(String type, Principal[] issuers) {
        return "EC".equals(type) ? new String[]{ALIAS} : null;
    }
    @Override public String chooseEngineServerAlias(String type, Principal[] issuers, javax.net.ssl.SSLEngine engine) {
        return chooseServerAlias(type, issuers, null);
    }
    @Override public PrivateKey getPrivateKey(String alias) { return ALIAS.equals(alias) ? key : null; }
    @Override public X509Certificate[] getCertificateChain(String alias) {
        return ALIAS.equals(alias) ? new X509Certificate[]{certificate} : null;
    }
    @Override public String[] getClientAliases(String type, Principal[] issuers) { return null; }
    @Override public String chooseClientAlias(String[] types, Principal[] issuers, Socket socket) { return null; }
}
