package dev.codespire.runworker;

import dev.codespire.runtime.k8s.ClusterSelfCheck;
import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * The cluster self-check's settings on the Kubernetes arm (M5-FR-38): whether it runs, and the worker as its probes
 * see it. Read only when that arm is selected; every value it refuses is a startup refusal naming its variable.
 *
 * <p>{@code skip} is for a worker that runs outside the cluster in development. The chart never sets it, and the
 * per-unit seal stays the gate for every run either way.
 */
@ApplicationScoped
public class KubernetesSelfCheckSettings {

    static final String MODE_VARIABLE = "SPIRE_RUN_K8S_SELF_CHECK";
    static final String WORKER_LABELS_VARIABLE = "SPIRE_RUN_K8S_SELF_CHECK_WORKER_LABELS";

    /** Whether the self-check runs at startup. */
    enum Mode {
        ENFORCE,
        SKIP
    }

    @ConfigProperty(name = "spire.run.k8s.self-check.mode")
    String mode;

    @ConfigProperty(name = "spire.run.k8s.self-check.worker-labels")
    String workerLabels;

    @ConfigProperty(name = "spire.run.k8s.own-namespace")
    Optional<String> ownNamespace;

    @ConfigProperty(name = "spire.run.k8s.pod-ip")
    Optional<String> podIp;

    /** {@code enforce} or {@code skip}; anything else refuses startup naming the variable. */
    Mode mode() {
        String value = mode == null ? "" : mode.strip().toLowerCase(Locale.ROOT);
        return switch (value) {
            case "enforce" -> Mode.ENFORCE;
            case "skip" -> Mode.SKIP;
            default -> throw new IllegalStateException(MODE_VARIABLE + " is " + mode + "; it must be enforce (the"
                    + " default: the run worker proves the cluster fit before it starts) or skip (a worker outside"
                    + " the cluster, in development only).");
        };
    }

    /** The worker as the probes see it: its pod IP on the canary's bound port, its namespace and its pod labels. */
    ClusterSelfCheck.Worker worker(int canaryPort) {
        String ip = required(podIp.orElse(null), KubernetesRuntimeSettings.POD_IP_VARIABLE);
        String namespace = required(ownNamespace.orElse(null), KubernetesRuntimeSettings.OWN_NAMESPACE_VARIABLE);
        Map<String, String> labels = KubernetesRuntimeSettings.labels(workerLabels == null ? "" : workerLabels,
                WORKER_LABELS_VARIABLE, "the run worker pod's own labels, such as app.kubernetes.io/name=spire");
        if (labels.isEmpty()) {
            // An empty selector would let the probes reach every pod of the worker's namespace, not the worker.
            throw new IllegalStateException(WORKER_LABELS_VARIABLE + " is empty; name the run worker pod's own labels,"
                    + " such as app.kubernetes.io/name=spire,app.kubernetes.io/component=run-worker.");
        }
        try {
            return new ClusterSelfCheck.Worker(ip + ":" + canaryPort, namespace, labels);
        } catch (IllegalArgumentException notAnAddress) {
            throw new IllegalStateException(KubernetesRuntimeSettings.POD_IP_VARIABLE + " is " + ip + ", which is not"
                    + " an IP address; set it from the pod's status.podIP.", notAnAddress);
        }
    }

    private static String required(String value, String variable) {
        String present = value == null ? "" : value.strip();
        if (present.isEmpty()) {
            throw new IllegalStateException(variable + " is not set; the cluster self-check needs it when"
                    + " SPIRE_RUN_RUNTIME is kubernetes. A worker outside the cluster, in development only, sets "
                    + MODE_VARIABLE + "=skip instead.");
        }
        return present;
    }
}
