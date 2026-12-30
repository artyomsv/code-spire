package dev.codespire.scm.github;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Leave each flushed response open while accepting the next GET on an independent connection. */
final class RawLogServer implements AutoCloseable {
    record Request(String line, String authorization) {}

    private final ServerSocket listener;
    private final List<Socket> sockets = new CopyOnWriteArrayList<>();
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final FutureTask<Void> worker;

    RawLogServer(String... responses) throws IOException {
        listener = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        worker = new FutureTask<>(() -> {
            serve(responses);
            return null;
        });
        Thread.ofVirtual().start(worker);
    }

    String url() {
        return "http://127.0.0.1:" + listener.getLocalPort();
    }

    List<Request> requests() {
        return List.copyOf(requests);
    }

    private void serve(String[] responses) throws IOException {
        while (!listener.isClosed()) {
            Socket socket;
            try {
                socket = listener.accept();
            } catch (IOException failure) {
                if (listener.isClosed()) return;
                throw failure;
            }
            sockets.add(socket);
            socket.setSoTimeout(3000);
            int index = requests.size();
            requests.add(readRequest(socket));
            String response = index < responses.length ? responses[index]
                    : "HTTP/1.1 500 Unexpected request\r\nContent-Length: 0\r\n\r\n";
            OutputStream out = socket.getOutputStream();
            out.write(response.getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
    }

    private static Request readRequest(Socket socket) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
        String line = reader.readLine();
        String authorization = null;
        String header;
        while ((header = reader.readLine()) != null && !header.isEmpty()) {
            if (header.regionMatches(true, 0, "Authorization:", 0, 14)) {
                authorization = header.substring(14).trim();
            }
        }
        return new Request(line, authorization);
    }

    @Override
    public void close() throws Exception {
        listener.close();
        try {
            worker.get(4, TimeUnit.SECONDS);
        } finally {
            for (Socket socket : sockets) socket.close();
        }
    }
}
