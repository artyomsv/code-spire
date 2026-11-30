package dev.codespire.publisher;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;

/**
 * {@code spire-listen --port <n>}: accepts every connection on the port and closes it at once, until the container is
 * stopped. The Kubernetes arm's cluster self-check uses it as the target one probe must reach and another must not.
 * Exit 2 on bad arguments; it never exits by itself otherwise.
 */
public final class ListenMain {

    static final int BAD_ARGUMENTS = 2;

    static final int FAILED = 1;

    private static final int MAX_PORT = 65_535;

    /** Binds the port and serves it; returns only when the socket closes. */
    interface Listener {

        void listen(int port) throws IOException;
    }

    private ListenMain() {
    }

    public static void main(String[] args) {
        int exitCode = run(args, Streams.system(), port -> {
            // A reachability target: it completes the TCP handshake and exchanges no byte, so TLS has nothing to protect.
            // nosemgrep: java.lang.security.audit.crypto.unencrypted-socket.unencrypted-server-socket
            try (ServerSocket socket = new ServerSocket(port)) {
                serve(socket);
            }
        });
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    static int run(String[] args, Streams streams, Listener listener) {
        int port;
        try {
            port = parse(args);
        } catch (IllegalArgumentException e) {
            streams.err().println("spire-listen: " + e.getMessage());
            return BAD_ARGUMENTS;
        }
        try {
            listener.listen(port);
            return 0;
        } catch (IOException e) {
            streams.err().println("spire-listen: cannot listen on port " + port + ": " + e.getMessage());
            return FAILED;
        }
    }

    static int parse(String[] args) {
        if (args.length != 2 || !"--port".equals(args[0])) {
            throw new IllegalArgumentException("usage: spire-listen --port <n>");
        }
        int port = Json.positive("--port", args[1]);
        if (port > MAX_PORT) {
            throw new IllegalArgumentException("--port must be at most " + MAX_PORT + ": " + args[1]);
        }
        return port;
    }

    /**
     * Accepts and closes connections until the socket is closed. A completed TCP handshake is all a probe measures, so
     * nothing is read or written.
     */
    static void serve(ServerSocket socket) throws IOException {
        while (!socket.isClosed()) {
            try {
                Socket accepted = socket.accept();
                accepted.close();
            } catch (SocketException closed) {
                if (socket.isClosed()) {
                    return;
                }
                throw closed;
            }
        }
    }
}
