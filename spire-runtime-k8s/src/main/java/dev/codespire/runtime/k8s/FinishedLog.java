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
 */
final class FinishedLog {

    /** The largest review answer (256 KiB, in parts), with room for its JSON escapes and the publisher's other lines. */
    static final int MAX_LOG_BYTES = 2 * 1024 * 1024;

    private final KubernetesClient client;

    private final String namespace;

    FinishedLog(KubernetesClient client, String namespace) {
        this.client = client;
        this.namespace = namespace;
    }

    Optional<String> read(String runId, LogChannel channel) {
        return read(UnitNames.unitPod(runId), channel == LogChannel.AGENT ? UnitPod.AGENT : UnitPod.PUBLISHER, runId);
    }

    /** The log of a publisher that ran after the agent, in its own pod; empty when that pod is gone. */
    Optional<String> readPublication(String runId) {
        return read(UnitNames.publisherPod(runId), PublisherPod.PUBLISHER, runId);
    }

    /** The log of any publisher that ran after the agent ({@link LatePublisher}); empty when its pod is gone. */
    Optional<String> readLate(LatePod.Target target) {
        return read(target.podName(), PublisherPod.PUBLISHER, target.runId());
    }

    /** The log of one container of any pod of the run; empty when that pod is gone. */
    Optional<String> readContainer(ContainerReport.PodContainer container, String runId) {
        return read(container.pod(), container.container(), runId);
    }

    private Optional<String> read(String pod, String container, String runId) {
        String what = "could not read the " + container + " log of run " + runId + " again";
        try (InputStream log = client.pods().inNamespace(namespace).withName(pod)
                .inContainer(container).limitBytes(MAX_LOG_BYTES).getLogInputStream()) {
            return Optional.of(new String(log.readNBytes(MAX_LOG_BYTES), StandardCharsets.UTF_8));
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
