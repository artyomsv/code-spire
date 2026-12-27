package dev.codespire.publisher;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A self-signed certificate for one day, and the server side that shows it.
 *
 * <p>Generated with {@code keytool} because the JDK exposes no public API to create one, and a committed fixture would
 * expire, would be a private key in the repository, and would tempt reuse.
 *
 * @param pem what a client must trust
 */
record TestCertificate(SSLContext server, Path pem) {

    private static final String PASSWORD = "TEST-keystore-password";

    /** @param names as keytool wants them, for example {@code dns:localhost,ip:127.0.0.1} */
    static TestCertificate of(Path dir, String names) throws Exception {
        Path keystore = dir.resolve("server.p12");
        Path pem = dir.resolve("ca.crt");
        keytool(dir, "-genkeypair", "-alias", "spire", "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=TEST",
                "-validity", "1", "-storetype", "PKCS12", "-keystore", keystore.toString(), "-storepass", PASSWORD,
                "-keypass", PASSWORD, "-ext", "SAN=" + names);
        keytool(dir, "-exportcert", "-rfc", "-alias", "spire", "-keystore", keystore.toString(), "-storepass", PASSWORD,
                "-file", pem.toString());
        return new TestCertificate(contextOf(keystore), pem);
    }

    private static SSLContext contextOf(Path keystore) throws Exception {
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(keystore)) {
            store.load(in, PASSWORD.toCharArray());
        }
        KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(store, PASSWORD.toCharArray());
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(), null, null);
        return context;
    }

    private static void keytool(Path dir, String... arguments) throws Exception {
        String[] command = new String[arguments.length + 1];
        command[0] = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        System.arraycopy(arguments, 0, command, 1, arguments.length);
        Process process = new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), "keytool failed: " + output);
    }
}
