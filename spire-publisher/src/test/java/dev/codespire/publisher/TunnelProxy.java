package dev.codespire.publisher;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** A stand-in for the clone's proxy: it keeps what it is asked for, and leads every tunnel to one place. */
final class TunnelProxy implements AutoCloseable {

    private final ServerSocket door = new ServerSocket(0, 4, InetAddress.getLoopbackAddress());

    private final InetSocketAddress behind;

    /** The first line of its answer. */
    volatile String answer = "HTTP/1.0 200 Connection established";

    /** Whether it takes a connection and says nothing. */
    volatile boolean silent;

    /** The whole head of each request. */
    final List<String> asked = new CopyOnWriteArrayList<>();

    TunnelProxy(InetSocketAddress behind) throws IOException {
        this.behind = behind;
        Thread.ofVirtual().start(this::accept);
    }

    InetSocketAddress address() {
        return new InetSocketAddress(door.getInetAddress(), door.getLocalPort());
    }

    ProxySelector selector() {
        return ProxySelector.of(address());
    }

    private void accept() {
        while (!door.isClosed()) {
            try {
                Socket client = door.accept();
                Thread.ofVirtual().start(() -> serve(client));
            } catch (IOException closed) {
                return;
            }
        }
    }

    private void serve(Socket client) {
        try (client; Socket store = new Socket()) {
            asked.add(headOf(client.getInputStream()));
            if (silent) {
                client.getInputStream().read(); // Until the client gives up.
                return;
            }
            client.getOutputStream().write((answer + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            store.connect(behind);
            Thread.ofVirtual().start(() -> copy(client, store));
            copy(store, client);
        } catch (IOException cut) {
            // The test reads what the client made of it.
        }
    }

    private static String headOf(InputStream in) throws IOException {
        StringBuilder head = new StringBuilder();
        while (head.indexOf("\r\n\r\n") < 0) {
            int next = in.read();
            if (next < 0) {
                throw new IOException("cut");
            }
            head.append((char) next);
        }
        return head.toString();
    }

    private static void copy(Socket from, Socket to) {
        try {
            from.getInputStream().transferTo(to.getOutputStream());
            to.shutdownOutput();
        } catch (IOException cut) {
            // As above.
        }
    }

    @Override
    public void close() throws IOException {
        door.close();
    }
}
