package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.client.Watch;
import io.fabric8.kubernetes.client.Watcher;
import io.fabric8.kubernetes.client.WatcherException;

import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Every publisher pod that a namespace had since the watch began, by its uid and deleted ones too. A list would miss a pod that
 * is gone, and a second pod of one run has the name of the first.
 */
public final class PublisherPods implements AutoCloseable {

    private static final Duration LIMIT = Duration.ofSeconds(60);

    private final String namespace;

    private final Set<String> publishers = ConcurrentHashMap.newKeySet();

    /** The uid of every pod of any kind. */
    private final Set<String> seen = ConcurrentHashMap.newKeySet();

    private final Watch watch;

    PublisherPods(String namespace) {
        this.namespace = namespace;
        this.watch = KindCluster.client().pods().inNamespace(namespace).watch(new Watcher<>() {
            @Override
            public void eventReceived(Action action, Pod pod) {
                remember(pod);
            }

            @Override
            public void onClose(WatcherException cause) {
                // uids() then waits for its marker in vain and says so.
            }
        });
    }

    private void remember(Pod pod) {
        Map<String, String> labels = pod.getMetadata().getLabels();
        if (labels != null && UnitPolicies.PUBLISHER_ROLE.equals(labels.get(UnitNames.ROLE_LABEL))) {
            publishers.add(pod.getMetadata().getUid());
        }
        seen.add(pod.getMetadata().getUid());
    }

    /** Makes a pod of its own first and waits until the watch has seen it, so everything from before is counted. */
    public Set<String> uids() throws InterruptedException {
        String marker = KindCluster.client().pods().inNamespace(namespace).resource(marker()).create().getMetadata().getUid();
        long deadline = System.nanoTime() + LIMIT.toNanos();
        while (!seen.contains(marker)) {
            if (System.nanoTime() >= deadline) {
                throw new IllegalStateException("the watch of the publisher pods is closed or far behind");
            }
            Thread.sleep(50);
        }
        return Set.copyOf(publishers);
    }

    /** No node has this label, so it never starts. It goes with the namespace. */
    private static Pod marker() {
        String name = "test-marker-" + UUID.randomUUID().toString().substring(0, 8);
        return new PodBuilder()
                .withNewMetadata().withName(name).addToLabels("spire-test", "TEST").endMetadata()
                .withNewSpec()
                .withRestartPolicy("Never")
                .addToNodeSelector("spire-test/no-node", "TEST")
                .addNewContainer()
                .withName("marker")
                .withImage(KindCluster.UNIT_IMAGE)
                .withImagePullPolicy("IfNotPresent")
                .withSecurityContext(KindCluster.restricted())
                .endContainer()
                .endSpec()
                .build();
    }

    @Override
    public void close() {
        watch.close();
    }
}
