package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.Service;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * The Kubernetes arm on the kind cluster, with the test images the CI job loaded. Shared with the run worker's tests,
 * which run a whole launch on the arm and may not reach into it.
 */
public final class KindRuntime {

    static final String PUBLISHER_IMAGE = "spire-publisher:TEST";

    static final String EGRESS_IMAGE = "spire-egress-proxy:TEST";

    private KindRuntime() {
    }

    /** The arm, placing its units in {@code namespace}. */
    public static KubernetesRunRuntime in(String namespace) {
        return runtime(config(namespace, EGRESS_IMAGE));
    }

    /**
     * The arm with a way to a forge and to a build store outside the cluster, each in its own rule.
     *
     * @param forgeCidr the block of the forge, which answers on port 80
     */
    public static KubernetesRunRuntime reaching(String namespace, String forgeCidr, StorePeer store) {
        return runtime(config(namespace, EGRESS_IMAGE, List.of(forgeCidr)).withStore(store));
    }

    /** A new namespace with a default-deny policy, named {@code prefix} plus a random suffix. */
    public static String newNamespace(String prefix) {
        return KindCluster.newNamespace(prefix);
    }

    /** Counts the publisher pods of a namespace from now on. */
    public static PublisherPods watchPublishers(String namespace) {
        return new PublisherPods(namespace);
    }

    public static void deleteNamespace(String namespace) {
        if (namespace != null) {
            KindCluster.client().namespaces().withName(namespace).delete();
        }
    }

    /** The cluster's config with the given egress proxy image; the canaries are the worker's and the API's. */
    static KubernetesRuntimeConfig config(String namespace, String egressImage) {
        return config(namespace, egressImage, List.of());
    }

    private static KubernetesRuntimeConfig config(String namespace, String egressImage, List<String> forgeCidrs) {
        return new KubernetesRuntimeConfig(namespace, PUBLISHER_IMAGE, egressImage,
                List.of(KindCluster.canaryTarget()), apiAddress(),
                KindCluster.dnsAddress(), "kube-system", Map.of("k8s-app", "kube-dns"), forgeCidrs, List.of(), 5,
                Duration.ofMillis(500), Duration.ofSeconds(60), Duration.ofSeconds(180), Duration.ofSeconds(120),
                "50m", "64Mi", KubernetesRuntimeConfig.NodeCanary.KUBELET);
    }

    static KubernetesRunRuntime runtime(KubernetesRuntimeConfig config) {
        return new KubernetesRunRuntime(KindCluster.client(), config,
                new RegistryImageReader(HttpClient.newHttpClient(), null));
    }

    /** The cluster's API service address, the unit pod's second canary. */
    static String apiAddress() {
        Service api = KindCluster.client().services().inNamespace("default").withName("kubernetes").get();
        return api.getSpec().getClusterIP() + ":" + api.getSpec().getPorts().getFirst().getPort();
    }
}
