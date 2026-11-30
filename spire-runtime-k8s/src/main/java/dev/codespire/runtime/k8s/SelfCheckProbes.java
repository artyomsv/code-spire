package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.ConfigMap;
import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.net.HttpURLConnection;
import java.time.Duration;
import java.util.List;

/**
 * Creates one self-check's objects, waits for its three probes and names the first that failed. The listener starts
 * first: the peer's control and the stranger's canary are its address. Every wait is bounded by one deadline, the start
 * timeout plus the seal deadline, counted from the start of the check.
 */
final class SelfCheckProbes {

    private static final Duration POLL = Duration.ofMillis(500);

    private final KubernetesClient client;

    private final KubernetesRuntimeConfig config;

    SelfCheckProbes(KubernetesClient client, KubernetesRuntimeConfig config) {
        this.client = client;
        this.config = config;
    }

    /** Returns when every probe sealed; throws {@link ClusterNotFitException} otherwise. */
    void run(String id, ClusterSelfCheck.Worker worker) {
        long deadline = System.nanoTime() + config.unitStartTimeout().plus(config.sealDeadline()).toNanos();
        ConfigMap anchor = create(SelfCheckManifests.anchor(id, config.namespace()));
        OwnerReference owner = UnitAnchor.ownerOf(anchor);
        SelfCheckManifests.Scope scope = new SelfCheckManifests.Scope(id, config, owner);
        for (NetworkPolicy policy : SelfCheckManifests.policies(scope, worker)) {
            create(policy);
        }
        create(SelfCheckManifests.listener(scope));
        String listenerIp = awaitListener(SelfCheckManifests.podName(id, SelfCheckManifests.LISTENER), deadline);
        List<Pod> probes = SelfCheckManifests.probes(scope, worker, listenerIp);
        for (Pod probe : probes) {
            create(probe);
        }
        for (SelfCheckManifests.Probe probe : SelfCheckManifests.Probe.values()) {
            if (probe == SelfCheckManifests.Probe.PEER) {
                continue;
            }
            judge(probe, awaitEnd(SelfCheckManifests.podName(id, probe.probeName()), deadline));
        }
    }

    /** A NotFound on a create is the run namespace that is not there; any other refusal leaves the check unfinished. */
    private <T extends HasMetadata> T create(T object) {
        String what = "could not create the " + object.getKind() + " " + object.getMetadata().getName();
        try {
            return client.resource(object).create();
        } catch (KubernetesClientException refused) {
            if (refused.getCode() == HttpURLConnection.HTTP_NOT_FOUND) {
                throw new ClusterNotFitException(ClusterNotFitException.RUN_NAMESPACE_MISSING, what + ": namespace "
                        + config.namespace() + " was not found (" + ApiServerFault.describe(refused) + ")");
            }
            throw ClusterNotFitException.unfinished(what, refused);
        }
    }

    private String awaitListener(String name, long deadline) {
        while (true) {
            Pod pod = present(name);
            String address = pod.getStatus() == null ? null : pod.getStatus().getPodIP();
            if (UnitStart.isStarted(pod, SelfCheckManifests.LISTENER) && address != null) {
                return address;
            }
            if (UnitStart.hasEnded(pod)) {
                throw unfinished(pod, "the listener ended before it listened");
            }
            if (System.nanoTime() > deadline) {
                throw unfinished(pod, "the listener did not listen in time");
            }
            pause(name);
        }
    }

    private Pod awaitEnd(String name, long deadline) {
        while (true) {
            Pod pod = present(name);
            if (UnitStart.exitOf(pod, SelfCheckManifests.SEAL) != null || UnitStart.hasEnded(pod)) {
                return pod;
            }
            if (System.nanoTime() > deadline) {
                throw unfinished(pod, "the probe " + name + " did not finish in time");
            }
            pause(name);
        }
    }

    /** Exit 0 passed. Exit 3 with the probe's own failure names it; any other ending leaves the check unfinished. */
    private void judge(SelfCheckManifests.Probe probe, Pod pod) {
        Integer exit = UnitStart.exitOf(pod, SelfCheckManifests.SEAL);
        if (exit != null && exit == 0) {
            return;
        }
        String name = pod.getMetadata().getName();
        if (exit == null || exit != UnitStart.SEAL_NOT_SEALED) {
            throw unfinished(pod, "the probe " + name + " ended with exit " + exit);
        }
        String line = ContainerReport.reportLine(client, config.namespace(),
                new ContainerReport.PodContainer(name, SelfCheckManifests.SEAL));
        String said = probe.probeName() + FetchFailureReport.oneLine(line);
        if (probe.isFailedBy(line)) {
            throw new ClusterNotFitException(probe.reason(), said);
        }
        throw new ClusterNotFitException(ClusterNotFitException.SELF_CHECK_UNFINISHED, said);
    }

    private Pod present(String name) {
        Pod pod;
        try {
            pod = client.pods().inNamespace(config.namespace()).withName(name).get();
        } catch (KubernetesClientException refused) {
            throw ClusterNotFitException.unfinished("could not read the pod " + name, refused);
        }
        if (pod == null) {
            throw new ClusterNotFitException(ClusterNotFitException.SELF_CHECK_UNFINISHED,
                    "the pod " + name + " is gone before it finished");
        }
        return pod;
    }

    private static ClusterNotFitException unfinished(Pod pod, String headline) {
        return new ClusterNotFitException(ClusterNotFitException.SELF_CHECK_UNFINISHED,
                UnitStartFailure.detail(headline, pod, List.of()));
    }

    private static void pause(String name) {
        try {
            Thread.sleep(POLL);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ClusterNotFitException(ClusterNotFitException.SELF_CHECK_UNFINISHED,
                    "interrupted while waiting for the pod " + name);
        }
    }
}
