package dev.codespire.publisher;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Where a signed link may lead when the name gives another answer than it gave the administrator. */
class StoreRouteTest extends StoredHandoffCase {

    private static final String PRIVATE = "10.0.0.7";
    private static final String PUBLIC = "192.0.2.10";
    private static final String PATH = "/TEST%2Fbucket/object" + StoreServer.QUERY;
    private static final ProxySelector A_PROXY = ProxySelector.of(InetSocketAddress.createUnresolved("proxy.example.test", 3128));

    @ParameterizedTest
    @ValueSource(strings = {PUBLIC, "127.0.0.1", "169.254.169.254", "0.0.0.0", "::1", "fe80::1", "2001:db8::1"})
    void plainHttpGoesToAPrivateAddressOnly(String address) {
        assertRefused(StoreUnavailableException.ADDRESS_REFUSED, "http", route(address));
        assertRefused(StoreUnavailableException.ADDRESS_REFUSED, "http", route(PRIVATE, address));
    }

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "169.254.169.254", "::1", "::ffff:169.254.169.254"})
    void httpsNeverGoesToThisMachineOrLinkLocal(String address) {
        assertRefused(StoreUnavailableException.ADDRESS_REFUSED, "https", route(address));
        assertRefused(StoreUnavailableException.ADDRESS_REFUSED, "https", new StoreRoute(names(address), A_PROXY));
    }

    /** The connection goes to what was checked, with the name and the path that the signature was made for. */
    @Test
    void plainHttpIsSentToTheAddressThatWasChecked() throws Exception {
        StoreRoute.Hop hop = route(PRIVATE).to(URI.create("http://store.example.test:39000" + PATH));

        assertEquals("http://" + PRIVATE + ":39000" + PATH, hop.target().toString());
        assertEquals("store.example.test:39000", hop.hostHeader());
        assertEquals("http://[fd00:0:0:0:0:0:0:7]" + PATH, route("fd00::7").to(link("http")).target().toString());
    }

    @Test
    void plainHttpAsksNoProxy() throws Exception {
        assertEquals("http://" + PRIVATE + PATH, new StoreRoute(names(PRIVATE), A_PROXY).to(link("http")).target().toString());
        assertRefused(StoreUnavailableException.UNREACHABLE, "http", new StoreRoute(StoreRouteTest::unknown, A_PROXY));
    }

    /** Behind such a proxy only the proxy can look a public name up. */
    @Test
    void httpsThroughTheProxyWorksWithoutALookupHere() throws Exception {
        assertEquals(link("https"), new StoreRoute(StoreRouteTest::unknown, A_PROXY).to(link("https")).target());
        assertRefused(StoreUnavailableException.UNREACHABLE, "https",
                new StoreRoute(StoreRouteTest::unknown, HttpClient.Builder.NO_PROXY));
    }

    @Test
    void httpsKeepsTheNameForTheCertificate() throws Exception {
        StoreRoute.Hop hop = route(PUBLIC).to(link("https"));

        assertEquals(link("https"), hop.target());
        assertNull(hop.hostHeader());
        assertFalse(hop.isDirect());
    }

    /** With a proxy that does not exist and a name that only this test knows, the request can only arrive directly. */
    @Test
    void theStoreGetsTheRequestAndTheNameThatWasSigned() throws Exception {
        ProxySelector before = ProxySelector.getDefault();
        ProxySelector.setDefault(A_PROXY);
        try {
            URI real = URI.create(store.link(OBJECT));
            URI named = URI.create("http://store.example.test:" + real.getPort() + "/" + OBJECT + StoreServer.QUERY);
            Path file = Files.writeString(dir.resolve("TEST-file"), "TEST content");

            try (StoreTransfer transfer = new StoreTransfer(named, route(real.getHost()))) {
                transfer.put(file, StoreBudget.of(Duration.ofSeconds(20), System::nanoTime));
            }

            assertArrayEquals("TEST content".getBytes(StandardCharsets.UTF_8), store.objects.get(OBJECT));
            assertEquals("store.example.test:" + real.getPort(), store.host);
        } finally {
            ProxySelector.setDefault(before);
        }
    }

    @Test
    void anUploadToAForbiddenAddressSendsNothing() throws Exception {
        URI real = URI.create(store.link(OBJECT));
        Map<String, String> env = upload();
        env.put(StoreSettings.PUT_URL, "http://127.0.0.1:" + real.getPort() + "/" + OBJECT + StoreServer.QUERY);

        assertEquals(1, HandoffStoreMain.run(env, stdout));

        assertEquals("{\"event\":\"store_failed\",\"cause\":\"address_refused\"}", output().strip());
        assertEquals(0, store.requests);
    }

    private static void assertRefused(String why, String scheme, StoreRoute route) {
        assertEquals(why, assertThrows(StoreUnavailableException.class, () -> route.to(link(scheme))).why());
    }

    private static URI link(String scheme) {
        return URI.create(scheme + "://store.example.test" + PATH);
    }

    private static StoreRoute route(String... addresses) {
        return new StoreRoute(names(addresses), HttpClient.Builder.NO_PROXY);
    }

    private static StoreRoute.HostLookup names(String... addresses) {
        return host -> {
            InetAddress[] found = new InetAddress[addresses.length];
            for (int i = 0; i < addresses.length; i++) {
                found[i] = InetAddress.getByName(addresses[i]);
            }
            return found;
        };
    }

    private static InetAddress[] unknown(String host) throws UnknownHostException {
        throw new UnknownHostException(host);
    }
}
