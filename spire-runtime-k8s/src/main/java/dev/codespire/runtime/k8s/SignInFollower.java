package dev.codespire.runtime.k8s;

import dev.codespire.runtime.TerminalText;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.dsl.LogWatch;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Follows a sign-in command's output on a daemon thread, so the link and the code reach the caller while the command
 * waits for a person. Each line loses its terminal codes ({@link TerminalText}); a blank line is dropped. A line's text
 * is never logged here.
 */
final class SignInFollower {

    private static final Logger LOG = LoggerFactory.getLogger(SignInFollower.class);

    private final KubernetesClient client;

    private final String namespace;

    /** Closes the log stream a follower thread reads, by unit id. */
    private final Map<String, Runnable> closers = new ConcurrentHashMap<>();

    SignInFollower(KubernetesClient client, String namespace) {
        this.client = client;
        this.namespace = namespace;
    }

    void follow(String unitId, Consumer<String> lines) {
        Thread.ofPlatform().daemon().name("spire-signin-log-" + UnitNames.digest(unitId))
                .start(() -> stream(unitId, lines));
    }

    /** Ends the follower of this sign-in, if one is reading. */
    void stop(String unitId) {
        Runnable close = closers.remove(unitId);
        if (close != null) {
            close.run();
        }
    }

    private void stream(String unitId, Consumer<String> lines) {
        String name = SignInNames.pod(unitId);
        try (LogWatch log = client.pods().inNamespace(namespace).withName(name).inContainer(SignInPod.SIGN_IN)
                .watchLog()) {
            InputStream output = log.getOutput();
            closers.put(unitId, () -> closeStream(output, log));
            PodLogs.follow(output, line -> deliver(line, lines));
        } catch (RuntimeException ended) {
            // Closed by destroy, or the stream broke. A sign-in that printed nothing is reported by the caller's own
            // wait for its prompt.
            LOG.debug("the log of a sign-in pod stopped: {}", ended.getClass().getSimpleName());
        } finally {
            closers.remove(unitId);
        }
    }

    private static void deliver(String line, Consumer<String> lines) {
        String plain = TerminalText.strip(line);
        if (!plain.isBlank()) {
            lines.accept(plain);
        }
    }

    /** The watch's own close leaves the response body open, so the body is closed first. */
    private static void closeStream(InputStream output, LogWatch log) {
        try {
            output.close();
        } catch (IOException alreadyBroken) {
            // The follower ends either way.
        }
        log.close();
    }
}
