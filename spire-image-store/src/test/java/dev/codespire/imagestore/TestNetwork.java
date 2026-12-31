package dev.codespire.imagestore;

import org.apache.hc.client5.http.ssl.DefaultClientTlsStrategy;
import org.apache.hc.client5.http.ssl.TlsSocketStrategy;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.time.Duration;
import java.util.Base64;
import java.util.List;

/**
 * The names of the tests' servers and one certificate for all of them. Every name leads to a private address of this
 * machine, because loopback is refused and no switch allows it. So the tests change who answers for a name and which
 * certificate is trusted, and no rule.
 */
final class TestNetwork {

    static final String REGISTRY = "registry.test";

    static final String SOURCE = "source.test";

    static final String ELSEWHERE = "elsewhere.test";

    /** Leads to 127.0.0.1, where the servers answer too. */
    static final String LOOPBACK = "loopback.test";

    static final String PASSWORD = "TEST-not-a-secret";

    /** Long enough that no test waits for one by accident. */
    static final RegistryClient.Limits LIMITS = new RegistryClient.Limits(Duration.ofSeconds(20), Duration.ofSeconds(20),
            Duration.ofSeconds(60), Duration.ofSeconds(60), Duration.ofSeconds(60), 20);

    private static final String ALIAS = "test";

    private static final Path KEY_STORE = makeKeyStore();

    private TestNetwork() {
    }

    static RegistryClient client() {
        return client(LIMITS);
    }

    static RegistryClient client(RegistryClient.Limits limits) {
        return new RegistryClient(TestNetwork::lookup, tls(), limits);
    }

    /** Checks the name in the certificate, as in production. */
    static TlsSocketStrategy tls() {
        return new DefaultClientTlsStrategy(trusting());
    }

    static Path keyStore() {
        return KEY_STORE;
    }

    static InetAddress[] lookup(String host) throws UnknownHostException {
        return new InetAddress[] {InetAddress.getByName(host.equals(LOOPBACK) ? "127.0.0.1" : ofThisMachine())};
    }

    static String certificatePem() {
        try {
            return pem("CERTIFICATE", keys().getCertificate(ALIAS).getEncoded());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static String privateKeyPem() {
        try {
            return pem("PRIVATE KEY", keys().getKey(ALIAS, PASSWORD.toCharArray()).getEncoded());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String ofThisMachine() {
        try {
            return NetworkInterface.networkInterfaces()
                    .flatMap(NetworkInterface::inetAddresses)
                    .filter(Inet4Address.class::isInstance)
                    .filter(InetAddress::isSiteLocalAddress)
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("this machine has no private IPv4 address"))
                    .getHostAddress();
        } catch (SocketException e) {
            throw new IllegalStateException("cannot read the network interfaces", e);
        }
    }

    /** For a server that is not WireMock. */
    static SSLContext serving() {
        try {
            KeyManagerFactory own = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            own.init(keys(), PASSWORD.toCharArray());
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(own.getKeyManagers(), null, null);
            return context;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static SSLContext trusting() {
        try {
            KeyStore trusted = KeyStore.getInstance("PKCS12");
            trusted.load(null, null);
            trusted.setCertificateEntry(ALIAS, keys().getCertificate(ALIAS));
            TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trust.init(trusted);
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, trust.getTrustManagers(), null);
            return context;
        } catch (GeneralSecurityException | IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static KeyStore keys() {
        try (InputStream file = Files.newInputStream(KEY_STORE)) {
            KeyStore keys = KeyStore.getInstance("PKCS12");
            keys.load(file, PASSWORD.toCharArray());
            return keys;
        } catch (GeneralSecurityException | IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The JDK can make a certificate only with its tool. */
    private static Path makeKeyStore() {
        try {
            Path folder = Files.createTempDirectory("spire-image-store-test");
            Path file = folder.resolve("test.p12");
            folder.toFile().deleteOnExit();
            Process tool = new ProcessBuilder(List.of(
                    Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                    "-genkeypair", "-alias", ALIAS, "-keyalg", "RSA", "-keysize", "2048", "-validity", "2",
                    "-dname", "CN=" + REGISTRY,
                    "-ext", "san=dns:" + REGISTRY + ",dns:" + SOURCE + ",dns:" + ELSEWHERE + ",dns:" + LOOPBACK,
                    "-storetype", "PKCS12", "-keystore", file.toString(), "-storepass", PASSWORD))
                    .redirectErrorStream(true)
                    .start();
            String said = new String(tool.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (tool.waitFor() != 0) {
                throw new IllegalStateException("keytool failed: " + said);
            }
            file.toFile().deleteOnExit();
            return file;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static String pem(String kind, byte[] content) {
        return "-----BEGIN " + kind + "-----\n"
                + Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(content)
                + "\n-----END " + kind + "-----\n";
    }
}
