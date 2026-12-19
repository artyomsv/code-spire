package dev.codespire.runtime.k8s;

import dev.codespire.runtime.LogChannel;
import dev.codespire.runtime.RuntimeCallFailedException;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.dsl.LogWatch;
import java.io.IOException;
import java.io.InputStream;
import java.util.function.Consumer;

/** Follows one container of a unit pod, for {@link KubernetesRunRuntime#attach}. */
final class LogFollow {

    private final KubernetesClient client;

    private final String namespace;

    private final Attachments attachments;

    LogFollow(KubernetesClient client, String namespace, Attachments attachments) {
        this.client = client;
        this.namespace = namespace;
        this.attachments = attachments;
    }

    void follow(String runId, LogChannel channel, Consumer<String> lines) {
        String container = channel == LogChannel.AGENT ? UnitPod.AGENT : UnitPod.PUBLISHER;
        try (LogWatch watch = client.pods().inNamespace(namespace)
                .withName(UnitNames.unitPod(runId)).inContainer(container).watchLog()) {
            InputStream output = watch.getOutput();
            attachments.follow(runId, new Attachments.LogStream(output, () -> closeStream(output, watch)), lines);
        } catch (KubernetesClientException refused) {
            throw ApiServerFault.failed("could not follow the " + container + " log of run " + runId, refused);
        } catch (RuntimeException broken) {
            // A log watch that cannot connect fails with its HTTP client's own exception (measured: a
            // CompletionException around a connect error that names the address), not a KubernetesClientException;
            // a read that breaks fails with the transport's. Either is named by its class only.
            throw new RuntimeCallFailedException("could not follow the " + container + " log of run "
                    + runId + " (" + broken.getClass().getSimpleName() + ")");
        }
    }

    /** The watch's own close leaves the response body open, so the body is closed first. */
    private static void closeStream(InputStream output, LogWatch watch) {
        try {
            output.close();
        } catch (IOException alreadyBroken) {
            // The read ends either way; the attach has returned already.
        }
        watch.close();
    }
}
