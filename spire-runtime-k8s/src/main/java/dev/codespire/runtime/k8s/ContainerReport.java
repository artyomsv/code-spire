package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.util.List;

/**
 * What an arm-owned check container said before it failed. {@code spire-seal} and {@code spire-fetch-closed} print one
 * JSON line; anything the JVM said comes before it. Shared by a unit's start and the cluster self-check, so both read a
 * failed seal alike.
 */
final class ContainerReport {

    private ContainerReport() {
    }

    /** A container's whole log, best effort: a log that cannot be read must not replace the real failure. */
    static List<String> fullLog(KubernetesClient client, String namespace, PodContainer container) {
        try {
            return linesOf(client.pods().inNamespace(namespace).withName(container.pod())
                    .inContainer(container.container()).getLog());
        } catch (KubernetesClientException unreadable) {
            return List.of();
        }
    }

    /** The container's report line, or empty when it printed none. */
    static String reportLine(KubernetesClient client, String namespace, PodContainer container) {
        return lastReportLine(fullLog(client, namespace, container));
    }

    /** The last JSON line; without one, the first line that is not blank. */
    static String lastReportLine(List<String> log) {
        String last = "";
        for (String line : log) {
            if (line.startsWith("{")) {
                last = line;
            } else if (last.isEmpty() && !line.isBlank()) {
                last = line;
            }
        }
        return last;
    }

    static List<String> linesOf(String log) {
        return log == null ? List.of() : log.lines().toList();
    }

    /** One container of one pod. */
    record PodContainer(String pod, String container) {
    }
}
