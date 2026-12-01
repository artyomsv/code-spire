package dev.codespire.runtime.k8s;

import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.runtime.TerminalText;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.dsl.LogWatch;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

/**
 * Follows a sign-in command's output on a daemon thread, so the link and the code reach the caller while the command
 * waits for a person. Each line loses its terminal codes ({@link TerminalText}); a blank line is dropped. A line's text
 * is never logged here.
 *
 * <p>The log is opened before {@link #follow} returns, so a log that cannot be opened fails the start by name instead
 * of leaving the caller to wait for a prompt that cannot come. The closer is registered before the thread starts, so a
 * {@link #stop} always finds it.
 */
final class SignInFollower {

    private static final Logger LOG = LoggerFactory.getLogger(SignInFollower.class);

    private static final String POD_FIELD = "signInPod";

    private static final String EXCEPTION_FIELD = "exceptionClass";

    private final KubernetesClient client;

    private final String namespace;

    /** Closes the log stream a follower thread reads, by unit id. */
    private final Map<String, Following> followers = new ConcurrentHashMap<>();

    SignInFollower(KubernetesClient client, String namespace) {
        this.client = client;
        this.namespace = namespace;
    }

    /** Opens the command's log, then reads it on its own thread; a log that cannot be opened is a named failure. */
    void follow(String unitId, Consumer<String> lines) {
        Following following = new Following(open(SignInNames.pod(unitId)));
        followers.put(unitId, following);
        Thread.ofPlatform().daemon().name("spire-signin-log-" + UnitNames.digest(unitId))
                .start(() -> stream(unitId, following, lines));
    }

    /** Ends the follower of this sign-in, if one is reading. */
    void stop(String unitId) {
        Following following = followers.remove(unitId);
        if (following != null) {
            following.close();
        }
    }

    /**
     * A followed log answers with whatever body the API server sends, a refusal's too, so one plain read of a byte
     * comes first: that read fails on a refusal, and the byte is dropped unread.
     */
    private LogWatch open(String podName) {
        try {
            client.pods().inNamespace(namespace).withName(podName).inContainer(SignInPod.SIGN_IN).limitBytes(1)
                    .getLog();
            return client.pods().inNamespace(namespace).withName(podName).inContainer(SignInPod.SIGN_IN).watchLog();
        } catch (KubernetesClientException refused) {
            throw ApiServerFault.failed("could not follow the log of the sign-in pod " + podName, refused);
        } catch (RuntimeException broken) {
            throw new RuntimeCallFailedException("could not follow the log of the sign-in pod " + podName + " ("
                    + broken.getClass().getSimpleName() + ")");
        }
    }

    private void stream(String unitId, Following following, Consumer<String> lines) {
        try {
            PodLogs.follow(following.log().getOutput(), line -> deliver(line, lines));
        } catch (RuntimeException ended) {
            if (!following.isClosed()) {
                warnEnded(SignInNames.pod(unitId), ended);
            }
        } finally {
            followers.remove(unitId, following);
            following.close();
        }
    }

    /** A stream that broke while nobody stopped it: the caller's prompt wait ends the sign-in; this says why. */
    private static void warnEnded(String podName, RuntimeException ended) {
        try (MDC.MDCCloseable pod = MDC.putCloseable(POD_FIELD, podName);
                MDC.MDCCloseable cause = MDC.putCloseable(EXCEPTION_FIELD, ended.getClass().getSimpleName())) {
            LOG.warn("the log of a sign-in pod broke before the sign-in ended");
        }
    }

    private static void deliver(String line, Consumer<String> lines) {
        String plain = TerminalText.strip(line);
        if (!plain.isBlank()) {
            lines.accept(plain);
        }
    }

    /** One open log and whether it was closed on purpose. Closing twice is harmless. */
    private record Following(LogWatch log, AtomicBoolean closed) {

        Following(LogWatch log) {
            this(log, new AtomicBoolean());
        }

        boolean isClosed() {
            return closed.get();
        }

        /** The watch's own close leaves the response body open, so the body is closed first. */
        void close() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            InputStream output = log.getOutput();
            try {
                if (output != null) {
                    output.close();
                }
            } catch (IOException alreadyBroken) {
                // The follower ends either way.
            }
            log.close();
        }
    }
}
