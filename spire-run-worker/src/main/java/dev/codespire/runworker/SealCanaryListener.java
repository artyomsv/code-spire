package dev.codespire.runworker;

import dev.codespire.runtime.RuntimeType;
import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.PreDestroy;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.Optional;

/**
 * The seal's canary on the cluster arm (M5): a listener on the worker's own pod IP that every unit pod must FAIL to
 * reach. It answers any pod when no policy stands in the way, so a seal that finds it closed proves a policy closed
 * it. It accepts a connection and closes it at once; it reads nothing and writes nothing.
 *
 * <p>Opened at startup only when {@code spire.run.runtime} is {@code kubernetes}; a Docker worker opens no port. A
 * port it cannot bind refuses startup, since every seal would otherwise find its canary closed for the wrong reason.
 */
@ApplicationScoped
public class SealCanaryListener {

    private static final Logger LOG = Logger.getLogger(SealCanaryListener.class);

    static final String PORT_VARIABLE = "SPIRE_RUN_K8S_SEAL_CANARY_PORT";

    /**
     * Lower than {@link KubernetesStartupCheck#PRIORITY}, so the canary listens before the cluster self-check probes
     * it; CDI notifies a lower priority value first.
     */
    static final int PRIORITY = KubernetesStartupCheck.PRIORITY - 10;

    private static final Duration ACCEPT_BACKOFF = Duration.ofMillis(100);

    @ConfigProperty(name = "spire.run.runtime")
    Optional<String> runtimeName;

    @ConfigProperty(name = "spire.run.k8s.seal.canary-port")
    int port;

    private volatile ServerSocket listener;

    void start(@Observes @Priority(PRIORITY) StartupEvent event) {
        if (WorkerRuntimes.selected(runtimeName.orElse(null)) != RuntimeType.KUBERNETES) {
            return;
        }
        try {
            // A reachability canary: it accepts and closes, and no byte crosses it, so TLS has nothing to protect.
            // nosemgrep: java.lang.security.audit.crypto.unencrypted-socket.unencrypted-socket
            ServerSocket socket = new ServerSocket();
            socket.bind(new InetSocketAddress("0.0.0.0", port));
            listener = socket;
        } catch (IOException e) {
            throw new UncheckedIOException("the seal's canary could not listen on port " + port + " ("
                    + PORT_VARIABLE + "); free the port or name another", e);
        }
        Thread.ofVirtual().name("seal-canary").start(this::acceptUntilClosed);
    }

    private void acceptUntilClosed() {
        ServerSocket socket = listener;
        while (!socket.isClosed()) {
            try (Socket ignored = socket.accept()) {
                // Accepted and closed: the connect is the whole answer.
            } catch (IOException e) {
                if (!socket.isClosed()) {
                    FieldedLog.warn(LOG, "the seal's canary dropped a connection", FieldedLog.exception(e));
                    // A failure that repeats (out of file handles) must not become a loop that spins and floods the log.
                    pauseAfterFailedAccept();
                }
            }
        }
    }

    private static void pauseAfterFailedAccept() {
        try {
            Thread.sleep(ACCEPT_BACKOFF);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /** The bound port, or -1 when this worker does not listen. */
    int listeningPort() {
        ServerSocket socket = listener;
        return socket == null || socket.isClosed() ? -1 : socket.getLocalPort();
    }

    @PreDestroy
    void stop() {
        ServerSocket socket = listener;
        if (socket == null) {
            return;
        }
        try {
            socket.close();
        } catch (IOException e) {
            FieldedLog.warn(LOG, "the seal's canary did not close cleanly", FieldedLog.exception(e));
        }
    }
}
