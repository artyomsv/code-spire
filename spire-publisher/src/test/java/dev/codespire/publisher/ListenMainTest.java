package dev.codespire.publisher;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ListenMainTest {

    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    private final List<Integer> listened = new ArrayList<>();

    private int run(String... args) {
        Streams streams = new Streams(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        return ListenMain.run(args, streams, listened::add);
    }

    @Test
    void aPortIsListenedOn() {
        assertEquals(0, run("--port", "8080"));

        assertEquals(List.of(8080), listened);
    }

    @Test
    void noPortIsABadArgument() {
        assertEquals(ListenMain.BAD_ARGUMENTS, run());
        assertTrue(err.toString(StandardCharsets.UTF_8).startsWith("spire-listen: usage"), err.toString());
        assertEquals(List.of(), listened);
    }

    @Test
    void aPortThatIsNotANumberOrOutOfRangeIsABadArgument() {
        assertEquals(ListenMain.BAD_ARGUMENTS, run("--port", "TEST"));
        assertEquals(ListenMain.BAD_ARGUMENTS, run("--port", "0"));
        assertEquals(ListenMain.BAD_ARGUMENTS, run("--port", "65536"));
        assertEquals(ListenMain.BAD_ARGUMENTS, run("--listen", "8080"));
        assertEquals(List.of(), listened);
    }

    /** A probe needs only the handshake: each connection is accepted and closed, and the next one is too. */
    @Test
    void everyConnectionIsAcceptedAndClosedUntilTheSocketCloses() throws Exception {
        ServerSocket socket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        CompletableFuture<Void> serving = CompletableFuture.runAsync(() -> {
            try {
                ListenMain.serve(socket);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });

        for (int attempt = 0; attempt < 2; attempt++) {
            try (Socket client = new Socket()) {
                client.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), socket.getLocalPort()), 2000);
                client.setSoTimeout(2000);
                InputStream in = client.getInputStream();
                assertEquals(-1, in.read(), "the listener closes the connection without a byte");
            }
        }
        socket.close();

        serving.get(5, TimeUnit.SECONDS);
    }
}
