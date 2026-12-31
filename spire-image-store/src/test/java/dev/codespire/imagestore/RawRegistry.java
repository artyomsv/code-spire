package dev.codespire.imagestore;

import javax.net.ssl.SSLServerSocket;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/**
 * A registry that answers a request at its headers and closes, which WireMock cannot do: it reads every body first. It
 * never says "100 Continue".
 */
final class RawRegistry implements AutoCloseable {

    /**
     * @param isAfterBody whether the whole body is read before the answer
     * @param head        the status line and the headers
     */
    record Answer(boolean isAfterBody, String head) {
    }

    /** The headers of each request, and the length of each body that was read. */
    final List<String> requests = new CopyOnWriteArrayList<>();

    final List<Integer> bodies = new CopyOnWriteArrayList<>();

    private final SSLServerSocket server;

    private final Function<String, Answer> answers;

    RawRegistry(Function<String, Answer> answers) {
        this.answers = answers;
        try {
            this.server = (SSLServerSocket) TestNetwork.serving().getServerSocketFactory().createServerSocket(0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Thread.ofPlatform().daemon().name("raw-registry").start(this::serve);
    }

    int port() {
        return server.getLocalPort();
    }

    private void serve() {
        while (!server.isClosed()) {
            try (Socket caller = server.accept()) {
                answer(caller);
            } catch (IOException e) {
                // This caller is gone, or the test is over. The test sees it from its own side.
            }
        }
    }

    private void answer(Socket caller) throws IOException {
        InputStream in = caller.getInputStream();
        StringBuilder head = new StringBuilder();
        while (head.indexOf("\r\n\r\n") < 0) {
            int next = in.read();
            if (next < 0) {
                return;
            }
            head.append((char) next);
        }
        requests.add(head.toString());
        Answer answer = answers.apply(head.toString());
        if (answer.isAfterBody()) {
            bodies.add(in.readNBytes(lengthIn(head.toString())).length);
        }
        caller.getOutputStream().write((answer.head() + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII));
        caller.getOutputStream().flush();
    }

    private static int lengthIn(String head) {
        return head.lines().filter(line -> line.toLowerCase().startsWith("content-length:"))
                .mapToInt(line -> Integer.parseInt(line.substring(line.indexOf(':') + 1).trim())).findFirst().orElse(0);
    }

    @Override
    public void close() throws IOException {
        server.close();
    }
}
