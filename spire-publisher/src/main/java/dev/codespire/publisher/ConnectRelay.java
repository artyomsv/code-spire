package dev.codespire.publisher;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * The way of an {@code http} link through a proxy. A client sends a plain request to a proxy with its whole address, and a
 * proxy writes that address into its log, with the signature in it. So the client asks this door on loopback instead, and
 * the request line that the proxy logs is {@code CONNECT <address>:<port>}: one tunnel for each connection, always to the
 * one target.
 *
 * <p>This keeps the link out of that log and hides it from nobody: the tunnel then carries the signed {@code http} request
 * as plain text, so the proxy and everyone on the way to the store could read it.
 */
final class ConnectRelay implements AutoCloseable {

    private static final int BACKLOG = 4;
    private static final int CONNECT_MILLIS = 10_000;
    private static final int MAX_HEAD_BYTES = 8 * 1024;
    /** How long a close waits for the thread that accepts. */
    private static final Duration ACCEPT_ENDS_WITHIN = Duration.ofSeconds(2);
    private static final Pattern ACCEPTED = Pattern.compile("HTTP/1\\.[01] 200( .*)?");

    private final ServerSocket door;

    private final Thread accepting = Thread.ofVirtual().unstarted(this::accept);

    private final InetSocketAddress proxy;

    private final String target;

    private final Set<Socket> open = ConcurrentHashMap.newKeySet();

    private ConnectRelay(ServerSocket door, InetSocketAddress proxy, String target) {
        this.door = door;
        this.proxy = proxy;
        this.target = target;
    }

    /** @param target the address and the port of the store */
    static ConnectRelay to(String target, InetSocketAddress proxy) throws StoreUnavailableException {
        try {
            // Loopback, so only this pod can connect, and the clone that opens it ends before the agent starts.
            // nosemgrep: java.lang.security.audit.crypto.unencrypted-socket.unencrypted-socket
            ServerSocket door = new ServerSocket(0, BACKLOG, InetAddress.ofLiteral("127.0.0.1"));
            ConnectRelay relay = new ConnectRelay(door, proxy, target);
            relay.accepting.start();
            return relay;
        } catch (IOException noDoor) {
            throw new StoreUnavailableException(StoreUnavailableException.UNREACHABLE);
        }
    }

    /** What the client connects to. */
    String authority() {
        return "127.0.0.1:" + door.getLocalPort();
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

    /** A failure only cuts the connection: the client then says that the store is unreachable. */
    private void serve(Socket client) {
        // A relay is only for a store without TLS, at a private address that was checked. The build in it is encrypted.
        // nosemgrep: java.lang.security.audit.crypto.unencrypted-socket.unencrypted-socket
        Socket tunnel = new Socket();
        try (client; tunnel) {
            keep(client);
            keep(tunnel);
            tunnel.connect(proxy, CONNECT_MILLIS);
            askFor(tunnel);
            Thread.ofVirtual().start(() -> copy(client, tunnel));
            copy(tunnel, client);
        } catch (IOException cut) {
            // Not reported: the text can name the proxy or the store.
        } finally {
            open.remove(client);
            open.remove(tunnel);
        }
    }

    private void keep(Socket socket) throws SocketException {
        open.add(socket);
        if (door.isClosed()) {
            throw new SocketException("closed");
        }
    }

    private void askFor(Socket tunnel) throws IOException {
        String request = "CONNECT " + target + " HTTP/1.1\r\nHost: " + target + "\r\n\r\n";
        tunnel.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
        String head = headOf(tunnel.getInputStream());
        if (!ACCEPTED.matcher(head.lines().findFirst().orElse("")).matches()) {
            throw new IOException("the proxy opened no tunnel");
        }
    }

    /** One byte at a time, because what comes after the head belongs to the client. */
    private static String headOf(InputStream answer) throws IOException {
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        while (!head.toString(StandardCharsets.US_ASCII).endsWith("\r\n\r\n")) {
            int next = answer.read();
            if (next < 0 || head.size() >= MAX_HEAD_BYTES) {
                throw new IOException("the proxy gave no whole answer");
            }
            head.write(next);
        }
        return head.toString(StandardCharsets.US_ASCII);
    }

    private static void copy(Socket from, Socket to) {
        try {
            from.getInputStream().transferTo(to.getOutputStream());
            to.shutdownOutput();
        } catch (IOException cut) {
            // One side is gone. The end of the store's answer closes both.
        }
    }

    @Override
    public void close() {
        quietly(door);
        awaitTheAcceptingThread();
        open.forEach(ConnectRelay::quietly);
    }

    /** While that thread is still in its accept, the port may take one more connection. The closed door is what ends it. */
    private void awaitTheAcceptingThread() {
        try {
            accepting.join(ACCEPT_ENDS_WITHIN);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }

    private static void quietly(AutoCloseable socket) {
        try {
            socket.close();
        } catch (Exception alreadyGone) {
            // Nothing is left to close.
        }
    }
}
