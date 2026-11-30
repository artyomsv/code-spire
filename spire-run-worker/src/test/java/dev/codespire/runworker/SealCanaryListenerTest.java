package dev.codespire.runworker;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The seal's canary: open on the cluster arm only, and it answers a connect by closing it. */
class SealCanaryListenerTest {

    private static final int CONNECT_TIMEOUT_MS = 5_000;

    private final SealCanaryListener listener = new SealCanaryListener();

    @AfterEach
    void stop() {
        listener.stop();
    }

    @Test
    void itAcceptsAConnectionAndClosesIt() throws IOException {
        listener.runtimeName = Optional.of("kubernetes");
        listener.port = 0;   // any free port; the shipped one is a setting

        listener.start(null);

        int port = listener.listeningPort();
        assertTrue(port > 0, "the listener is bound");
        try (Socket probe = new Socket()) {
            probe.connect(new InetSocketAddress("127.0.0.1", port), CONNECT_TIMEOUT_MS);
            probe.setSoTimeout(CONNECT_TIMEOUT_MS);
            InputStream in = probe.getInputStream();
            assertEquals(-1, in.read(), "the canary writes nothing and closes the connection");
        }
    }

    @Test
    void itDoesNotListenWhenTheRuntimeIsDocker() {
        listener.runtimeName = Optional.of("docker");
        listener.port = 0;

        listener.start(null);

        assertEquals(-1, listener.listeningPort());
    }
}
