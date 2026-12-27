package dev.codespire.publisher;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What is left of a relay when its close returns. The proxy here takes a connection and never answers. */
class ConnectRelayCloseTest {

    /** One close can win the race with the thread that accepts by luck. */
    private static final int CLOSES = 200;

    private ServerSocket proxy;

    @BeforeEach
    void aSilentProxy() throws IOException {
        proxy = new ServerSocket(0, CLOSES, InetAddress.ofLiteral("127.0.0.1"));
        proxy.setSoTimeout(10_000);
    }

    @AfterEach
    void close() throws IOException {
        proxy.close();
    }

    private ConnectRelay relay() throws StoreUnavailableException {
        return ConnectRelay.to("10.0.0.7:39000", (InetSocketAddress) proxy.getLocalSocketAddress());
    }

    private static Socket connected(ConnectRelay relay) throws IOException {
        Socket client = new Socket();
        try {
            client.connect(new InetSocketAddress("127.0.0.1", URI.create("http://" + relay.authority()).getPort()), 5_000);
            client.setSoTimeout(10_000);
            return client;
        } catch (IOException refused) {
            client.close();
            throw refused;
        }
    }

    /** A socket that gets the free port as its own can connect to itself, and that is no answer of the relay. */
    private static boolean isTaken(ConnectRelay relay) {
        try (Socket client = connected(relay)) {
            return client.getLocalPort() != client.getPort();
        } catch (IOException refused) {
            return false;
        }
    }

    @Test
    void afterACloseThePortTakesNobody() throws Exception {
        for (int i = 0; i < CLOSES; i++) {
            ConnectRelay relay = relay();
            try (Socket client = connected(relay); Socket tunnel = proxy.accept()) {
                relay.close();

                assertFalse(isTaken(relay), "close " + i + " of a relay to " + tunnel.getLocalPort() + " left the door open");
                assertTrue(client.isConnected());
            }
        }
    }

    /** A stop of the clone interrupts it. The connections go all the same, and the caller still sees the stop. */
    @Test
    void aCloseThatIsInterruptedCutsWhoIsThereAndKeepsTheInterrupt() throws Exception {
        ConnectRelay relay = relay();
        try (Socket client = connected(relay); Socket tunnel = proxy.accept()) {
            Thread.currentThread().interrupt();

            relay.close();

            assertTrue(Thread.interrupted(), "the interrupt was lost");
            assertTrue(isCut(client), "the connection stayed open to " + tunnel.getLocalPort());
        } finally {
            Thread.interrupted(); // The next test runs on this thread.
        }
    }

    /** The thread that accepts ends only when the door is shut, so a wait for it before that would last to its limit. */
    @Test
    void aCloseOfAnIdleRelayDoesNotWaitForTheLimit() throws Exception {
        long start = System.nanoTime();
        for (int i = 0; i < 5; i++) {
            relay().close();
        }

        assertTrue(System.nanoTime() - start < Duration.ofSeconds(5).toNanos(), "each close waited");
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
