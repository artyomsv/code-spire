package dev.codespire.objectstore;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** A stand-in for answers that an HTTP server library does not give: bytes in drops, or a header that is missing. */
final class RawStore implements AutoCloseable {

    private final ServerSocket socket;

    private final String head;

    private final Duration betweenDrops;

    /** Answers one request with this head, and then with one byte after each pause until the caller goes away. */
    RawStore(String head, Duration betweenDrops) throws IOException {
        this.socket = new ServerSocket(0);
        this.head = head;
        this.betweenDrops = betweenDrops;
        Thread.ofPlatform().daemon().start(this::answer);
    }

    String endpoint() {
        return "http://" + TestAddresses.ofThisMachine() + ":" + socket.getLocalPort();
    }

    @Override
    public void close() throws IOException {
        socket.close();
    }

    private void answer() {
        try (Socket caller = socket.accept()) {
            readRequest(caller.getInputStream());
            OutputStream out = caller.getOutputStream();
            out.write((head + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            out.flush();
            while (!betweenDrops.isZero()) {
                Thread.sleep(betweenDrops);
                out.write('x');
                out.flush();
            }
        } catch (IOException callerIsGone) {
            // The caller gave up, or the test closed the server. Both end the answer.
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void readRequest(InputStream in) throws IOException {
        StringBuilder request = new StringBuilder();
        int next = in.read();
        while (next != -1 && request.indexOf("\r\n\r\n") < 0) {
            request.append((char) next);
            if (request.indexOf("\r\n\r\n") < 0) {
                next = in.read();
            }
        }
    }
}
