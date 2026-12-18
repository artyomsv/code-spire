package dev.codespire.runtime.k8s;

import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.runtime.UnitNotStartedException;
import io.fabric8.kubernetes.api.model.ContainerState;
import io.fabric8.kubernetes.api.model.ContainerStatus;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.dsl.ContainerResource;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * Waits for a unit's pods to start, and names why one did not. Every wait is bounded. A failure
 * deletes nothing here: what explains it is read into its detail first, and {@code create} then removes the unit.
 */
final class UnitStart {

    /** {@code spire-seal}: a canary answered, or the control did not, or the rounds never passed. */
    static final int SEAL_NOT_SEALED = 3;

    /** {@code spire-fetch-closed}: the fetch proxy still answered after the close. */
    static final int FETCH_NOT_CLOSED = 4;

    static final String POLICY_NOT_ENFORCED = "network_policy_not_enforced";

    static final String FETCH_PROXY_NOT_CLOSED = "fetch_proxy_not_closed";

    private static final Duration POLL = Duration.ofMillis(500);

    private static final String PHASE_SUCCEEDED = "Succeeded";

    private static final String PHASE_FAILED = "Failed";

    private final KubernetesClient client;

    private final KubernetesRuntimeConfig config;

    UnitStart(KubernetesClient client, KubernetesRuntimeConfig config) {
        this.client = client;
        this.config = config;
    }

    /** Where the unit pod finds its proxies; {@code web} is null for a unit without one. */
    record ProxyAddresses(String proxy, String web) {
    }

    /** Waits until every proxy of the unit passed its startup probe, all within one start timeout. */
    ProxyAddresses awaitProxies(RunUnitSpec spec) {
        long deadline = System.nanoTime() + config.unitStartTimeout().toNanos();
        String proxy = awaitListening(UnitNames.proxyPod(spec.runId()),
                List.of(ProxyPod.MODEL_PROXY, ProxyPod.EGRESS_PROXY, ProxyPod.FETCH_PROXY), deadline);
        String web = spec.web() == null ? null
                : awaitListening(UnitNames.webPod(spec.runId()), List.of(WebPod.WEB_PROXY), deadline);
        return new ProxyAddresses(proxy, web);
    }

    private String awaitListening(String name, List<String> proxies, long deadline) {
        Duration limit = config.unitStartTimeout();
        ImagePullWait images = new ImagePullWait(limit);
        while (true) {
            Pod pod = present(name);
            failIfSealFailed(pod, ProxyPod.SEAL);
            failIfAnyInitFailed(pod, "an init container of the proxy pod failed");
            failIfUncreatable(pod);
            failIfImageMissing(pod, images);
            if (hasEnded(pod)) {
                throw failure(pod, "the proxy pod ended before its proxies started");
            }
            if (proxies.stream().allMatch(proxy -> isStarted(pod, proxy)) && pod.getStatus().getPodIP() != null) {
                return pod.getStatus().getPodIP();
            }
            if (System.nanoTime() > deadline) {
                throw failure(pod, "the proxies of " + name + " did not start within " + limit);
            }
            pause(name);
        }
    }

    /** Waits until the unit pod's agent is running (or already finished), mapping each init failure to its cause. */
    void awaitAgent(String runId) {
        String name = UnitNames.unitPod(runId);
        Duration limit = config.unitStartTimeout().plus(config.sealDeadline()).plus(config.initTimeout());
        ImagePullWait images = new ImagePullWait(config.unitStartTimeout());
        long deadline = System.nanoTime() + limit.toNanos();
        while (true) {
            Pod pod = present(name);
            failIfSealFailed(pod, UnitPod.SEAL);
            failIfFetchFailed(pod, runId);
            failIfFetchProxyOpen(pod);
            // Before the generic check: once the agent ran, a publisher stopped by its end is no start failure.
            if (hasStarted(pod, UnitPod.AGENT)) {
                return;
            }
            failIfAnyInitFailed(pod, "an init container of the unit pod failed");
            failIfUncreatable(pod);
            failIfImageMissing(pod, images);
            if (hasEnded(pod)) {
                throw failure(pod, "the unit pod ended before its agent started");
            }
            if (System.nanoTime() > deadline) {
                throw failure(pod, "the agent of " + name + " did not start within " + limit);
            }
            pause(name);
        }
    }

    /** Waits until the publisher pod's publisher runs, or has run already. */
    void awaitPublisher(String runId) {
        String name = UnitNames.publisherPod(runId);
        Duration limit = config.unitStartTimeout().plus(config.sealDeadline());
        ImagePullWait images = new ImagePullWait(config.unitStartTimeout());
        long deadline = System.nanoTime() + limit.toNanos();
        while (true) {
            Pod pod = presentWithin(name, deadline);
            if (hasStarted(pod, PublisherPod.PUBLISHER)) {
                return;
            }
            failIfSealFailed(pod, PodSupport.SEAL);
            failIfAnyInitFailed(pod, "an init container of the publisher pod failed");
            failIfUncreatable(pod);
            failIfImageMissing(pod, images);
            if (hasEnded(pod)) {
                throw failure(pod, "the publisher pod ended before its publisher started");
            }
            if (System.nanoTime() > deadline) {
                throw failure(pod, "the publisher of " + name + " did not start within " + limit);
            }
            pause(name);
        }
    }

    /** A read the API server refused is a runtime that is not available, never a raw client error. */
    private Pod present(String name) {
        Pod pod;
        try {
            pod = client.pods().inNamespace(config.namespace()).withName(name).get();
        } catch (KubernetesClientException unreadable) {
            throw UnitNotStartedException.runtime("could not read the pod " + name + " while it started: "
                    + ApiServerFault.describe(unreadable));
        }
        if (pod == null) {
            throw UnitNotStartedException.runtime("the pod " + name + " is gone before it started");
        }
        return pod;
    }

    /** {@link #present} that rides out an API server's short fault: the agent's work is paid for by now. */
    private Pod presentWithin(String name, long deadline) {
        Pod pod;
        try {
            pod = TransientReads.within(() -> client.pods().inNamespace(config.namespace()).withName(name).get(), deadline,
                    "could not read the pod " + name + " while it started");
        } catch (RuntimeCallFailedException unreadable) {
            throw UnitNotStartedException.runtime(unreadable.getMessage());
        }
        if (pod == null) {
            throw UnitNotStartedException.runtime("the pod " + name + " is gone before it started");
        }
        return pod;
    }

    private void failIfSealFailed(Pod pod, String seal) {
        Integer exit = exitOf(pod, seal);
        if (exit != null && exit == SEAL_NOT_SEALED) {
            String line = ContainerReport.lastReportLine(fullLog(pod, seal));
            throw UnitNotStartedException.runtime(POLICY_NOT_ENFORCED + FetchFailureReport.oneLine(line));
        }
    }

    /** The Docker arm's exception and text for a failed clone, so the worker classifies it unchanged. */
    private void failIfFetchFailed(Pod pod, String runId) {
        Integer exit = exitOf(pod, UnitPod.FETCH);
        if (exit != null && exit != 0) {
            throw new IllegalStateException("init container failed with exit " + exit + " for run " + runId
                    + FetchFailureReport.of(fullLog(pod, UnitPod.FETCH)));
        }
    }

    private void failIfFetchProxyOpen(Pod pod) {
        Integer exit = exitOf(pod, UnitPod.FETCH_CLOSED);
        if (exit != null && exit == FETCH_NOT_CLOSED) {
            String line = ContainerReport.lastReportLine(fullLog(pod, UnitPod.FETCH_CLOSED));
            throw UnitNotStartedException.runtime(FETCH_PROXY_NOT_CLOSED + FetchFailureReport.oneLine(line));
        }
    }

    private void failIfAnyInitFailed(Pod pod, String headline) {
        List<ContainerStatus> inits = pod.getStatus() == null ? null : pod.getStatus().getInitContainerStatuses();
        if (inits == null) {
            return;
        }
        for (ContainerStatus init : inits) {
            Integer exit = exitOf(init);
            if (exit != null && exit != 0) {
                throw failure(pod, headline);
            }
        }
    }

    /** A container the kubelet cannot build never starts by waiting, so create fails now with the kubelet's message. */
    private void failIfUncreatable(Pod pod) {
        UnitStartFailure.configError(pod).ifPresent(uncreatable -> {
            throw UnitNotStartedException.runtime(UnitStartFailure.detail("a container of "
                    + pod.getMetadata().getName() + " cannot be created: " + uncreatable, pod, List.of()));
        });
    }

    /** Before the wait's own end, which for the agent is long after an image that will never come is known. */
    private void failIfImageMissing(Pod pod, ImagePullWait images) {
        if (images.isOver(pod, System.nanoTime())) {
            throw failure(pod, "the image of a container of " + pod.getMetadata().getName() + " could not be pulled");
        }
    }

    /** The detail of a start that failed for no named cause: the pod's state and the failed container's tail. */
    private UnitNotStartedException failure(Pod pod, String headline) {
        List<String> tail = firstFailed(pod).map(name -> tailLog(pod, name)).orElse(List.of());
        String detail = UnitStartFailure.detail(headline, pod, tail);
        return UnitStartFailure.isImageProblem(pod)
                ? UnitNotStartedException.imageProblem(detail)
                : UnitNotStartedException.runtime(detail);
    }

    private static Optional<String> firstFailed(Pod pod) {
        for (ContainerStatus status : UnitStartFailure.statuses(pod)) {
            Integer exit = exitOf(status);
            if (exit != null && exit != 0) {
                return Optional.of(status.getName());
            }
        }
        return Optional.empty();
    }

    /** A container's whole log, best effort ({@link ContainerReport#fullLog}). */
    private List<String> fullLog(Pod pod, String container) {
        return ContainerReport.fullLog(client, config.namespace(),
                new ContainerReport.PodContainer(pod.getMetadata().getName(), container));
    }

    /** The last lines of a container's log, best effort, as {@link #fullLog}. */
    private List<String> tailLog(Pod pod, String container) {
        try {
            return ContainerReport.linesOf(containerOf(pod, container).tailingLines(UnitStartFailure.TAIL_LINES)
                    .getLog());
        } catch (KubernetesClientException unreadable) {
            return List.of();
        }
    }

    private ContainerResource containerOf(Pod pod, String container) {
        return client.pods().inNamespace(config.namespace()).withName(pod.getMetadata().getName()).inContainer(container);
    }

    static boolean hasEnded(Pod pod) {
        String phase = pod.getStatus() == null ? null : pod.getStatus().getPhase();
        return PHASE_SUCCEEDED.equals(phase) || PHASE_FAILED.equals(phase);
    }

    static boolean isStarted(Pod pod, String container) {
        return statusOf(pod, container).map(status -> Boolean.TRUE.equals(status.getStarted())).orElse(false);
    }

    /** Whether the container runs, or ran: a start that was missed between two polls is no failure. */
    static boolean hasStarted(Pod pod, String container) {
        Optional<ContainerState> state = statusOf(pod, container).map(ContainerStatus::getState);
        return state.map(s -> s.getRunning() != null || s.getTerminated() != null).orElse(false);
    }

    static Integer exitOf(Pod pod, String container) {
        return statusOf(pod, container).map(UnitStart::exitOf).orElse(null);
    }

    private static Integer exitOf(ContainerStatus status) {
        ContainerState state = status.getState();
        return state == null || state.getTerminated() == null ? null : state.getTerminated().getExitCode();
    }

    private static Optional<ContainerStatus> statusOf(Pod pod, String container) {
        for (ContainerStatus status : UnitStartFailure.statuses(pod)) {
            if (container.equals(status.getName())) {
                return Optional.of(status);
            }
        }
        return Optional.empty();
    }

    private static void pause(String name) {
        try {
            Thread.sleep(POLL);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw UnitNotStartedException.runtime("interrupted while waiting for the pod " + name + " to start");
        }
    }
}
