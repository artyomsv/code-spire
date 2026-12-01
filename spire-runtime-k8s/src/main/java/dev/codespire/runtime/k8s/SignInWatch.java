package dev.codespire.runtime.k8s;

import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.runtime.SignInRuntime.Exit;
import dev.codespire.runtime.SignInStartFailed;
import dev.codespire.secrets.SealedEnvelope;
import io.fabric8.kubernetes.api.model.ContainerStatus;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.dsl.PodResource;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The waits and the log reads of one sign-in pod: until its command runs, until it ends, and the courier's one line.
 * Every wait is bounded; every failure is a {@link RuntimeCallFailedException} that names the API server's answer by
 * code and reason only ({@link ApiServerFault}).
 */
final class SignInWatch {

    /** The courier prints on TERM, which the kubelet sends once the command has ended. */
    static final Duration COURIER_WAIT = Duration.ofSeconds(45);

    /** An envelope of the largest plain text is under 64 KiB; twice that leaves room for the JVM's own lines. */
    static final int MAX_COURIER_LOG_BYTES = 128 * 1024;

    static final String COURIER_RESTARTED = "courier_restarted";

    static final String REPLACED = "sign_in_pod_replaced";

    static final String IMAGE_UNAVAILABLE = "image_unavailable";

    private static final Duration POLL = Duration.ofMillis(500);

    /** A pod's Status reason is a CamelCase word ("DeadlineExceeded"); anything else is not carried. */
    private static final Pattern REASON = Pattern.compile("[A-Za-z]{1,64}");

    private final KubernetesClient client;

    private final String namespace;

    SignInWatch(KubernetesClient client, String namespace) {
        this.client = client;
        this.namespace = namespace;
    }

    /**
     * Returns once the sign-in command of the pod this start created runs, or has run already; a seal that failed is
     * the cluster's fault. Each step a read shows is reported on the way. A pod of the same name with another uid is
     * not this start's, so it fails the start as {@link Unowned}, like a pod that is gone.
     */
    void awaitSignIn(Pod created, Duration limit, SignInSteps steps) {
        String podName = created.getMetadata().getName();
        long deadline = System.nanoTime() + limit.toNanos();
        while (true) {
            Pod pod = present(podName, created.getMetadata().getUid());
            failIfSealFailed(pod);
            failIfCourierRestarted(pod);
            steps.observe(pod);
            if (SignInSteps.hasStarted(pod, SignInPod.SIGN_IN)) {
                return;
            }
            failIfStuck(pod);
            if (System.nanoTime() > deadline) {
                throw owned(SignInStartFailed.START_WINDOW_SPENT, pod,
                        "the sign-in command of " + podName + " did not start within " + limit);
            }
            if (!pause()) {
                throw new Unowned("interrupted while the sign-in pod " + podName + " started");
            }
        }
    }

    /**
     * A start failure that says nothing about the sign-in: its pod is gone or another start's, or this worker was
     * interrupted. The arm rethrows it as a plain {@link RuntimeCallFailedException}, never as
     * {@link SignInStartFailed}.
     */
    static final class Unowned extends RuntimeException {
        Unowned(String message) {
            super(message, null, false, true);
        }
    }

    /** A pod that is gone, or that cannot be read until the wait ends, is a fault and never a timeout. */
    Exit awaitExit(String podName, Duration within) {
        long deadline = System.nanoTime() + within.toNanos();
        KubernetesClientException lastError = null;
        while (true) {
            try {
                Optional<Exit> exit = exitOf(podName);
                if (exit.isPresent()) {
                    return exit.orElseThrow();
                }
                lastError = null;
            } catch (KubernetesClientException unreadable) {
                lastError = unreadable;
            }
            if (System.nanoTime() > deadline) {
                return lastError == null ? new Exit.StillRunning()
                        : new Exit.Unobservable("the sign-in pod " + podName + " could not be read: "
                                + ApiServerFault.describe(lastError));
            }
            if (!pause()) {
                return new Exit.Unobservable("interrupted");
            }
        }
    }

    /**
     * The courier's one result line: an envelope or {@link SealedEnvelope#NONE}. Empty when its log holds none, or more
     * than one: anything else in that log is the JVM's own output, never a result. A courier that restarted printed
     * into a log this read cannot see whole, so that is a fault of the arm, not an empty result. Every read here is
     * tried again on a transient fault until {@link #COURIER_WAIT} ends: the command has ended by now, and a lost read
     * would lose a credential the person already approved.
     */
    Optional<String> courierLine(String podName) {
        long deadline = System.nanoTime() + COURIER_WAIT.toNanos();
        if (awaitCourierEnd(podName, deadline).isEmpty()) {
            return Optional.empty();
        }
        List<String> log = TransientReads.within(() -> courierLog(podName), deadline,
                "could not read the courier log of " + podName);
        Optional<Pod> after = readUntil(podName, deadline);
        if (after.isEmpty()) {
            return Optional.empty();
        }
        failIfCourierRestarted(after.orElseThrow());
        return onlyResultLine(log);
    }

    /** True once a read answers that the pod is gone; a failed read proves nothing and the next one may answer. */
    boolean awaitGone(String podName, Duration within) {
        long deadline = System.nanoTime() + within.toNanos();
        while (true) {
            try {
                if (podOf(podName).get() == null) {
                    return true;
                }
            } catch (KubernetesClientException unreadable) {
                // Not gone until a read says so.
            }
            if (System.nanoTime() > deadline || !pause()) {
                return false;
            }
        }
    }

    static Optional<String> onlyResultLine(List<String> log) {
        List<String> results = log.stream()
                .filter(line -> SealedEnvelope.NONE.equals(line) || line.startsWith(SealedEnvelope.PREFIX))
                .toList();
        return results.size() == 1 ? Optional.of(results.getFirst()) : Optional.empty();
    }

    /** The pod, until the courier has ended or the wait is over; empty once the pod is gone. */
    private Optional<Pod> awaitCourierEnd(String podName, long deadline) {
        while (true) {
            Optional<Pod> pod = readUntil(podName, deadline);
            if (pod.isEmpty() || UnitStart.exitOf(pod.orElseThrow(), SignInPod.COURIER) != null
                    || System.nanoTime() > deadline || !pause()) {
                return pod;
            }
        }
    }

    /** One read of the courier's log; {@link TransientReads} names its failures. */
    private List<String> courierLog(String podName) {
        try (InputStream log = podOf(podName).inContainer(SignInPod.COURIER).limitBytes(MAX_COURIER_LOG_BYTES)
                .getLogInputStream()) {
            return new String(log.readNBytes(MAX_COURIER_LOG_BYTES), StandardCharsets.UTF_8).lines().toList();
        } catch (IOException broken) {
            throw new UncheckedIOException(broken);
        }
    }

    private Optional<Pod> readUntil(String podName, long deadline) {
        return TransientReads.within(() -> Optional.ofNullable(podOf(podName).get()), deadline,
                "could not read the sign-in pod " + podName);
    }

    private Optional<Exit> exitOf(String podName) {
        Pod pod = podOf(podName).get();
        if (pod == null) {
            return Optional.of(new Exit.Unobservable("the sign-in pod " + podName + " is gone"));
        }
        Integer exit = UnitStart.exitOf(pod, SignInPod.SIGN_IN);
        if (exit != null) {
            return Optional.of(new Exit.Observed(exit));
        }
        if (UnitStart.hasEnded(pod)) {
            return Optional.of(new Exit.Unobservable("the sign-in pod " + podName + " ended without an exit code"
                    + reasonOf(pod)));
        }
        return Optional.empty();
    }

    private static String reasonOf(Pod pod) {
        String reason = pod.getStatus().getReason();
        return reason != null && REASON.matcher(reason).matches() ? " (" + reason + ")" : "";
    }

    private Optional<Pod> read(String podName) {
        try {
            return Optional.ofNullable(podOf(podName).get());
        } catch (KubernetesClientException unreadable) {
            throw ApiServerFault.failed("could not read the sign-in pod " + podName, unreadable);
        }
    }

    private Pod present(String podName, String uid) {
        Pod pod = read(podName).orElseThrow(() -> new Unowned(
                "the sign-in pod " + podName + " is gone before its command started"));
        if (!uid.equals(pod.getMetadata().getUid())) {
            throw new Unowned(REPLACED + ": the sign-in pod " + podName
                    + " was replaced by another start's before its command started");
        }
        return pod;
    }

    private void failIfSealFailed(Pod pod) {
        Integer exit = UnitStart.exitOf(pod, SignInPod.SEAL);
        if (exit != null && exit == UnitStart.SEAL_NOT_SEALED) {
            List<String> log = ContainerReport.fullLog(client, namespace,
                    new ContainerReport.PodContainer(pod.getMetadata().getName(), SignInPod.SEAL));
            throw new SignInStartFailed(SignInStartFailed.POLICY_NOT_ENFORCED, UnitStart.POLICY_NOT_ENFORCED
                    + FetchFailureReport.oneLine(ContainerReport.lastReportLine(log)));
        }
    }

    private static void failIfCourierRestarted(Pod pod) {
        for (ContainerStatus status : UnitStartFailure.statuses(pod)) {
            if (SignInPod.COURIER.equals(status.getName()) && status.getRestartCount() != null
                    && status.getRestartCount() > 0) {
                throw new RuntimeCallFailedException(COURIER_RESTARTED + ": the courier of "
                        + pod.getMetadata().getName() + " restarted, so nothing it printed is used");
            }
        }
    }

    /**
     * An init container that failed, a container the kubelet cannot build or whose image it cannot pull, or a pod that
     * ended: none starts within a sign-in's start window.
     */
    private static void failIfStuck(Pod pod) {
        for (String init : List.of(SignInPod.SEAL, SignInPod.COURIER)) {
            Integer exit = UnitStart.exitOf(pod, init);
            if (exit != null && exit != 0) {
                throw failure(pod, "the " + init + " container of " + pod.getMetadata().getName() + " failed");
            }
        }
        Optional<String> uncreatable = UnitStartFailure.configError(pod);
        if (uncreatable.isPresent()) {
            throw failure(pod, "a container of " + pod.getMetadata().getName() + " cannot be created: "
                    + uncreatable.orElseThrow());
        }
        if (UnitStartFailure.isImageProblem(pod)) {
            throw owned(SignInStartFailed.IMAGE_UNAVAILABLE, pod, IMAGE_UNAVAILABLE + ": an image of "
                    + pod.getMetadata().getName() + " cannot be pulled");
        }
        if (UnitStart.hasEnded(pod)) {
            throw failure(pod, "the sign-in pod " + pod.getMetadata().getName() + " ended before its command started");
        }
    }

    private static RuntimeCallFailedException failure(Pod pod, String headline) {
        return new RuntimeCallFailedException(UnitStartFailure.detail(headline, pod, List.of()));
    }

    private static SignInStartFailed owned(String reason, Pod pod, String headline) {
        return new SignInStartFailed(reason, UnitStartFailure.detail(headline, pod, List.of()));
    }

    private PodResource podOf(String podName) {
        return client.pods().inNamespace(namespace).withName(podName);
    }

    /** @return false when interrupted, with the flag set again */
    private static boolean pause() {
        try {
            Thread.sleep(POLL);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
