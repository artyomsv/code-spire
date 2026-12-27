package dev.codespire.publisher;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import dev.codespire.objectstore.TestAddresses;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.spi.InetAddressResolver;
import java.net.spi.InetAddressResolver.LookupPolicy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;

import javax.net.ssl.SSLContext;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A direct {@code https} link goes to the address that was checked. The names here end in {@code .test}, which no name
 * server knows. So a request that arrives at the store proves that the HTTP client itself was given the kept answer.
 */
class CheckedAddressesTest {

    private static final String OBJECT = "TEST-object";
    private static final String NAMED = "certified.example.test";

    @TempDir
    Path dir;

    private SSLContext before;
    private ProxySelector proxyBefore;
    private HttpsServer server;
    private StoreServer store;

    @BeforeEach
    void start() throws Exception {
        before = SSLContext.getDefault();
        TestCertificate certificate = TestCertificate.of(dir, "dns:" + NAMED + ",ip:" + TestAddresses.ofThisMachine());
        CorporateTransport.trustOnly(certificate.pem());
        server = HttpsServer.create(new InetSocketAddress(0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(certificate.server()));
        store = new StoreServer(server);
        // Last, so a start that fails leaves nothing behind. The transfer asks this process, and a factory run has a proxy.
        proxyBefore = ProxySelector.getDefault();
        ProxySelector.setDefault(HttpClient.Builder.NO_PROXY);
    }

    @AfterEach
    void stop() {
        if (proxyBefore != null) {
            ProxySelector.setDefault(proxyBefore);
        }
        SSLContext.setDefault(before);
        javax.net.ssl.HttpsURLConnection.setDefaultSSLSocketFactory(before.getSocketFactory());
        if (store != null) {
            store.close();
        }
    }

    @Test
    void directHttpsConnectsToTheCheckedAddressWithTheNameOfTheLink() throws Exception {
        put(NAMED);

        assertArrayEquals("TEST content".getBytes(StandardCharsets.UTF_8), store.objects.get(OBJECT));
        assertEquals(NAMED + ":" + server.getAddress().getPort(), store.host);
        assertEquals(List.of(NAMED), store.tlsNames);
    }

    /** The certificate is good for the address and for another name. Only the name of the link counts. */
    @Test
    void theCertificateMustBeForTheNameOfTheLink() {
        StoreUnavailableException refused = assertThrows(StoreUnavailableException.class, () -> put("other.example.test"));

        assertEquals(StoreUnavailableException.TLS, refused.why());
        assertEquals(0, store.requests);
    }

    private void put(String host) throws Exception {
        StoreRoute route = new StoreRoute(asked -> new InetAddress[] {InetAddress.getByName(TestAddresses.ofThisMachine())},
                HttpClient.Builder.NO_PROXY);
        URI link = URI.create("https://" + host + ":" + server.getAddress().getPort() + "/" + OBJECT + StoreServer.QUERY);
        Path file = Files.writeString(dir.resolve("TEST-file"), "TEST content");
        try (StoreTransfer transfer = new StoreTransfer(link, route)) {
            transfer.put(file, StoreBudget.of(Duration.ofSeconds(20), System::nanoTime));
        }
    }

    /** What the name server says later, here an address of this machine, is not asked for. */
    @Test
    void aKeptNameIsNotLookedUpAgainAndEveryOtherOneIs() throws Exception {
        InetAddress checked = InetAddress.getByName("10.0.0.7");
        InetAddress later = InetAddress.getByName("127.0.0.1");
        InetAddressResolver resolver = CheckedAddresses.before(systemThatSays(later));

        CheckedAddresses.keep("Kept.example.test", checked);

        assertEquals(List.of(checked), resolver.lookupByName("kept.EXAMPLE.test", ANY).toList());
        assertEquals(List.of(later), resolver.lookupByName("free.example.test", ANY).toList());
        assertEquals("TEST-name", resolver.lookupByAddress(checked.getAddress()));
    }

    private static final LookupPolicy ANY = LookupPolicy.of(LookupPolicy.IPV4 | LookupPolicy.IPV6);

    private static InetAddressResolver systemThatSays(InetAddress address) {
        return new InetAddressResolver() {
            @Override
            public Stream<InetAddress> lookupByName(String host, LookupPolicy policy) throws UnknownHostException {
                return Stream.of(address);
            }

            @Override
            public String lookupByAddress(byte[] asked) {
                return "TEST-name";
            }
        };
    }
}
