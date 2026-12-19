package dev.codespire.runtime.k8s;

import dev.codespire.runtime.LogChannel;
import dev.codespire.runtime.RuntimeCallFailedException;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * A unit pod container's whole log, read once while the pod exists: a second look for a run whose live follow ended
 * before the publisher's answer reached it (artyomsv/code-spire#555). It uses the {@code pods/log} read the chart's Role
 * already grants.
 *
 * <p>Bounded twice, like {@link ProxyRecords}: the API server is asked for at most {@link #MAX_LOG_BYTES}, and no more
 * than that is kept whatever it sends. A cut last line is left to the reader's parser, which skips a line it cannot
 * read. A pod that is gone has no log. Any other failure is named by the API server's code and reason only.
 *
 * <p>A publisher that ran after the agent answers only through its log, and the answer that counts is its last lines:
 * the head a gate accepted, a failure after a push. A byte limit keeps the start of a log, so such a log is read with a
 * larger bound ({@link #MAX_LATE_LOG_BYTES}) and one that reaches the bound is refused, never used
 * ({@link CutLogException}): a cut log would park a build on an earlier head than the gate accepted, and report
 * success (artyomsv/code-spire#609).
 *
 * <p>The bound is not the only cut. The kubelet rotates a container's log at its own size (10 MiB by default) and this
 * read serves the current file only, so a larger log comes back without its START and under the bound: the last lines
 * are there, which is what a gate's answer needs, and an earlier line is lost with no sign.
 */
final class FinishedLog {

    /** The largest review answer (256 KiB, in parts), with room for its JSON escapes and the publisher's other lines. */
    static final int MAX_LOG_BYTES = 2 * 1024 * 1024;

    /**
     * A gate prints one line for each bundle of a build (500 at most), and each line lists the paths changed since the
     * base. 16 MiB holds 500 lines of 32 KiB.
     */
    static final int MAX_LATE_LOG_BYTES = 16 * 1024 * 1024;

    private final KubernetesClient client;

    private final String namespace;

    private final int lateLimit;

    FinishedLog(KubernetesClient client, String namespace) {
        this(client, namespace, MAX_LATE_LOG_BYTES);
    }

    /** With another bound for a late publisher's log, so a test can reach it. */
    FinishedLog(KubernetesClient client, String namespace, int lateLimit) {
        this.client = client;
        this.namespace = namespace;
        this.lateLimit = lateLimit;
    }

    /** One container of one pod of a run. */
    private record Source(String pod, String container, String runId) {
    }

    Optional<String> read(String runId, LogChannel channel) {
        return read(UnitNames.unitPod(runId), channel == LogChannel.AGENT ? UnitPod.AGENT : UnitPod.PUBLISHER, runId);
    }

    /** The log of a publisher that ran after the agent, in its own pod; empty when that pod is gone. */
    Optional<String> readPublication(String runId) {
        return readUncut(new Source(UnitNames.publisherPod(runId), PublisherPod.PUBLISHER, runId));
    }

    /** The log of any publisher that ran after the agent ({@link LatePublisher}); empty when its pod is gone. */
    Optional<String> readLate(LatePod.Target target) {
        return readUncut(new Source(target.podName(), PublisherPod.PUBLISHER, target.runId()));
    }

    /** A late publisher's log up to the bound, or a refusal: one that reaches the bound may lack the lines that decide. */
    private Optional<String> readUncut(Source source) {
        Optional<byte[]> log = bytes(source, lateLimit);
        if (log.isPresent() && log.get().length >= lateLimit) {
            throw new CutLogException("the " + source.container() + " log of run " + source.runId()
                    + " reached " + lateLimit + " bytes, so its last lines may be missing; its answer is not used");
        }
        return log.map(bytes -> new String(bytes, StandardCharsets.UTF_8));
    }

    /** The log of one container of any pod of the run; empty when that pod is gone. */
    Optional<String> readContainer(ContainerReport.PodContainer container, String runId) {
        return read(container.pod(), container.container(), runId);
    }

    private Optional<String> read(String pod, String container, String runId) {
        return bytes(new Source(pod, container, runId), MAX_LOG_BYTES)
                .map(bytes -> new String(bytes, StandardCharsets.UTF_8));
    }

    private Optional<byte[]> bytes(Source source, int limit) {
        String what = "could not read the " + source.container() + " log of run " + source.runId() + " again";
        try (InputStream log = client.pods().inNamespace(namespace).withName(source.pod())
                .inContainer(source.container()).limitBytes(limit).getLogInputStream()) {
            return Optional.of(log.readNBytes(limit));
        } catch (KubernetesClientException refused) {
            if (refused.getCode() == HttpURLConnection.HTTP_NOT_FOUND) {
                return Optional.empty();
            }
            throw ApiServerFault.failed(what, refused);
        } catch (IOException | RuntimeException broken) {
            // A read that breaks fails with the transport's own exception, whose message may name the address.
            throw new RuntimeCallFailedException(what + " (" + broken.getClass().getSimpleName() + ")");
        }
    }
}
