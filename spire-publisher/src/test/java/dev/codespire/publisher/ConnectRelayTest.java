package dev.codespire.publisher;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.objectstore.TestAddresses;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A clone reaches the store at the address that the run worker gave it, through its proxy, and the {@code CONNECT} request
 * that the proxy logs has no link. The tunnel itself carries the signed request as plain text.
 */
class ConnectRelayTest extends StoredHandoffCase {

    private static final String GIVEN = "10.0.0.7";
    private static final String NAMED = "http://store.example.test:39000/" + OBJECT + StoreServer.QUERY;

    private ProxySelector before;
    private TunnelProxy proxy;

    @BeforeEach
    void behindAProxy() throws Exception {
        before = ProxySelector.getDefault();
        proxy = new TunnelProxy(new InetSocketAddress("127.0.0.1", URI.create(store.link(OBJECT)).getPort()));
        ProxySelector.setDefault(proxy.selector());
    }

    @AfterEach
    void outAgain() throws Exception {
        ProxySelector.setDefault(before);
        proxy.close();
    }

    private static StoreRoute given(String address) throws StoreUnavailableException {
        return StoreRoute.of(Map.of("SPIRE_STORE_ADDRESS", address));
    }

    private Path read(String link) throws Exception {
        Path file = dir.resolve("TEST-read");
        try (StoreTransfer transfer = new StoreTransfer(URI.create(link), given(GIVEN))) {
            assertTrue(transfer.get(new StoreTransfer.Target(file, 1024),
                    StoreBudget.of(Duration.ofSeconds(20), System::nanoTime)));
        }
        return file;
    }

    @Test
    void theConnectRequestHasTheAddressAndThePortAlone() throws Exception {
        store.objects.put(OBJECT, "TEST content".getBytes(StandardCharsets.UTF_8));

        Path file = read(NAMED);

        assertArrayEquals("TEST content".getBytes(StandardCharsets.UTF_8), Files.readAllBytes(file));
        assertEquals(List.of("CONNECT 10.0.0.7:39000 HTTP/1.1\r\nHost: 10.0.0.7:39000\r\n\r\n"), proxy.asked);
        assertEquals("store.example.test:39000", store.host, "the name that the signature was made for");
    }

    @Test
    void aLinkWithoutAPortMeansPort80() throws Exception {
        store.objects.put(OBJECT, "TEST content".getBytes(StandardCharsets.UTF_8));

        read(NAMED.replace(":39000", ""));

        assertTrue(proxy.asked.getFirst().startsWith("CONNECT 10.0.0.7:80 "), proxy.asked.toString());
    }

    @Test
    void aRefusedTunnelIsAStoreThatCannotBeReached() {
        proxy.answer = "HTTP/1.0 403 Filtered";

        StoreUnavailableException cut = assertThrows(StoreUnavailableException.class, () -> read(NAMED));

        assertEquals(StoreUnavailableException.UNREACHABLE, cut.why());
        assertEquals(0, store.requests);
        assertFalse(cut.getMessage().contains(GIVEN), cut.getMessage());
    }

    @Test
    void aSilentProxyEndsWithTheTime() throws Exception {
        proxy.silent = true;
        try (StoreTransfer transfer = new StoreTransfer(URI.create(NAMED), given(GIVEN))) {
            StoreUnavailableException late = assertThrows(StoreUnavailableException.class, () -> transfer.get(
                    new StoreTransfer.Target(dir.resolve("TEST-read"), 1024),
                    StoreBudget.of(Duration.ofSeconds(1), System::nanoTime)));
            assertEquals(StoreUnavailableException.NO_TIME, late.why());
        }
    }

    /** The run worker checked it, and it is checked again: this container may not trust a wrong variable. */
    @ParameterizedTest
    @ValueSource(strings = {"192.0.2.10", "127.0.0.1", "169.254.169.254", "::1", "store.example.test"})
    void aPlainLinkGoesToAGivenPrivateAddressOnly(String address) {
        StoreUnavailableException refused = assertThrows(StoreUnavailableException.class,
                () -> given(address).to(URI.create(NAMED)));

        assertEquals(StoreUnavailableException.ADDRESS_REFUSED, refused.why());
        assertTrue(proxy.asked.isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "169.254.169.254", "::1"})
    void anEncryptedLinkNeverGoesToThisMachine(String address) {
        assertEquals(StoreUnavailableException.ADDRESS_REFUSED, assertThrows(StoreUnavailableException.class,
                () -> given(address).to(URI.create("https://given.example.test/TEST"))).why());
    }

    /** No name server knows this name, so a route proves that nobody was asked. The proxy gets the name, for TLS. */
    @Test
    void anEncryptedLinkKeepsItsNameAndNeedsNoLookup() throws Exception {
        URI link = URI.create("https://given.example.test/TEST");

        StoreRoute.Hop hop = given("192.0.2.10").to(link);

        assertEquals(link, hop.target());
        assertFalse(hop.isDirect());
        assertNull(hop.relay());
    }

    @Test
    void withoutAProxyTheGivenAddressIsCalled() throws Exception {
        ProxySelector.setDefault(java.net.http.HttpClient.Builder.NO_PROXY);

        StoreRoute.Hop hop = given(GIVEN).to(URI.create(NAMED));

        assertEquals("http://10.0.0.7:39000/" + OBJECT + StoreServer.QUERY, hop.target().toString());
        assertNull(hop.relay());
    }

    /** The whole way of a clone: the object of another run, through the proxy, to the directory of its bundles. */
    @Test
    void aCloneReadsItsCheckpointThroughTheProxy() {
        assertEquals(0, storedDirectly());
        Map<String, String> env = download();
        env.put(StoreSettings.GET_URL, NAMED);
        env.put(StoreSettings.ADDRESS, GIVEN);

        assertEquals(0, StoredHandoff.fetchOrReport(env, new StoredHandoff.Wanted("c".repeat(40), dir.resolve("read")),
                new OutcomeWriter(stdout)), output());

        assertTrue(Files.exists(dir.resolve("read").resolve(StoredHandoff.BUNDLE)));
        assertEquals(1, proxy.asked.size());
    }

    /** An upload has no given address, so it asks no proxy. */
    private int storedDirectly() {
        int exit = HandoffStoreMain.run(upload(), stdout);
        assertTrue(proxy.asked.isEmpty());
        return exit;
    }

    /** An answer that never ends must not fill the memory of the clone. */
    @Test
    void aProxyThatAnswersWithoutEndOpensNoTunnel() {
        proxy.answer = "HTTP/1.0 200 OK\r\nTEST: " + "a".repeat(8 * 1024);

        StoreUnavailableException cut = assertThrows(StoreUnavailableException.class, () -> read(NAMED));

        assertEquals(StoreUnavailableException.UNREACHABLE, cut.why());
        assertEquals(0, store.requests);
    }

    private static Socket connected(String host, ConnectRelay relay) throws IOException {
        Socket client = new Socket();
        try {
            client.connect(new InetSocketAddress(host, URI.create("http://" + relay.authority()).getPort()), 5_000);
            client.setSoTimeout(10_000);
            return client;
        } catch (IOException refused) {
            client.close();
            throw refused;
        }
    }

    /** Whoever can connect gets a way to the store, so no other machine may. */
    @Test
    void onlyThisMachineCanAskTheRelay() throws Exception {
        try (ConnectRelay relay = ConnectRelay.to(GIVEN + ":39000", proxy.address())) {
            assertThrows(IOException.class, () -> connected(TestAddresses.ofThisMachine(), relay).close());

            connected("127.0.0.1", relay).close();
        }
    }

    @Test
    void aClosedRelayTakesNobodyAndCutsWhoIsThere() throws Exception {
        ConnectRelay relay = ConnectRelay.to(GIVEN + ":39000", proxy.address());
        try (Socket client = connected("127.0.0.1", relay)) {
            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (proxy.asked.isEmpty()) {
                assertTrue(System.nanoTime() < deadline, "no tunnel was asked for");
                Thread.onSpinWait();
            }

            relay.close();

            assertTrue(isCut(client), "the connection stayed open");
            assertThrows(IOException.class, () -> connected("127.0.0.1", relay).close());
        }
    }

    private static boolean isCut(Socket client) throws IOException {
        try {
            return client.getInputStream().read() < 0;
        } catch (SocketTimeoutException stillOpen) {
            return false;
        } catch (SocketException reset) {
            return true;
        }
    }
}
