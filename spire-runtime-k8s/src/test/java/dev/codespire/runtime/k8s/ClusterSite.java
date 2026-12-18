package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.NamespaceBuilder;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.ServiceBuilder;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * A small site in a namespace of its own on the test cluster, with a name the cluster's DNS answers. It stands in for
 * what an administrator opens for a repository: its address is private, as an internal package registry's.
 *
 * @param address the site pod's address
 */
record ClusterSite(String namespace, String address) {

    static final String NAME = "test-site";
    static final String ANSWER = "TEST-site-answer";

    static ClusterSite start() {
        String namespace = "test-site-" + UUID.randomUUID().toString().substring(0, 8);
        KindCluster.client().namespaces().resource(new NamespaceBuilder().withNewMetadata().withName(namespace)
                .addToLabels("spire-test", "TEST").endMetadata().build()).create();
        Pod site = new PodBuilder()
                .withNewMetadata().withName(NAME).withNamespace(namespace).addToLabels("app", NAME).endMetadata()
                .withNewSpec().withRestartPolicy("Always")
                .withNewSecurityContext().addNewSysctl("net.ipv4.ip_unprivileged_port_start", "0").endSecurityContext()
                .addNewContainer().withName("site").withImage(KindCluster.UNIT_IMAGE).withImagePullPolicy("IfNotPresent")
                .withCommand("/bin/sh", "-c", "nc -ll -p 80 -e /usr/local/bin/spire-test-site").endContainer().endSpec().build();
        KindCluster.client().pods().inNamespace(namespace).resource(site).create();
        KindCluster.client().services().inNamespace(namespace).resource(new ServiceBuilder()
                .withNewMetadata().withName(NAME).withNamespace(namespace).endMetadata()
                .withNewSpec().withClusterIP("None").withSelector(Map.of("app", NAME)).addNewPort().withPort(80).endPort()
                .endSpec().build()).create();
        String address = KindCluster.client().pods().inNamespace(namespace).withName(NAME).waitUntilCondition(
                pod -> pod != null && pod.getStatus() != null && pod.getStatus().getPodIP() != null
                        && "Running".equals(pod.getStatus().getPhase()), 120, TimeUnit.SECONDS).getStatus().getPodIP();
        return new ClusterSite(namespace, address);
    }

    String host() {
        return NAME + "." + namespace + ".svc.cluster.local";
    }

    void remove() {
        ClusterUnits.deleteNamespace(namespace);
    }

    /**
     * Cilium never matches a pod of its own cluster by address, so this stand-in for an internal registry stays closed
     * there even when its block is allowed (deploy/README.md says so). A registry outside the cluster is matched.
     */
    static boolean isMatchedByAddress() {
        return KindCluster.client().apps().daemonSets().inNamespace("kube-system").withName("cilium").get() == null;
    }
}
