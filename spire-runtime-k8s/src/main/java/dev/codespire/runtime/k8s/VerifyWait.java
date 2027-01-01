package dev.codespire.runtime.k8s;

import dev.codespire.runtime.RuntimeCallFailedException;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;

/**
 * Waits for one pod of a verify to end, and says how the wait ended. A verify has one time limit for all its pods, so
 * the deadline comes from the caller. A pod that cannot start has a bound of its own: its own deadline counts from its
 * start, so a pod that no node can take would never reach it.
 *
 * <p>Nothing is deleted here. A deleted pod has no log, so the caller reads what it needs first.
 */
final class VerifyWait {
    /** How one wait ended. */
    enum End {
        /** The pod ended by itself. */
        ENDED,
        /** The verify's time limit passed, here or at the pod's own deadline. */
        TIMED_OUT,
        /** The caller's answer changed: the build may not be checked any more. */
        STOPPED,
        /** The pod never ran its first container, or a later check's container cannot be made, and waiting will not help. */
        NOT_STARTED,
        /** The check whose turn it is did not get its image, and the checks before it passed ({@link CheckImageWait}). */
        NO_IMAGE,
        /** The pod is gone, or could not be read before the time limit. */
        GONE,
        /** The pod's container passed its startup probe and the pod has an address ({@link #awaitListening}). */
        LISTENING
    }

    /** @param pod the pod as it was last read, or null when it is gone */
    record Awaited(Pod pod, End end, String detail) {
    }

    /** The limits of one verify: when its time is over, and whether it may still go on. */
    record Bounds(long deadline, BooleanSupplier mayContinue) {
        long secondsLeft() {
            return Math.max(1, Duration.ofNanos(deadline - System.nanoTime()).toSeconds());
        }

        boolean isOver() {
            return System.nanoTime() > deadline;
        }
    }

    /**
     * Which pod, and the container whose start means the pod runs.
     *
     * @param checks how many checks the pod runs one after the other, each in an image of its own; 0 for a pod with none
     */
    record Target(String pod, String firstContainer, int checks) {
        Target(String pod, String firstContainer) {
            this(pod, firstContainer, 0);
        }
    }

    static final Duration POLL = Duration.ofSeconds(1);
    private final KubernetesClient client;
    private final KubernetesRuntimeConfig config;

    VerifyWait(KubernetesClient client, KubernetesRuntimeConfig config) {
        this.client = client;
        this.config = config;
    }

    Awaited await(Target target, Bounds bounds) {
        Watch watch = new Watch(target, bounds);
        while (true) {
            Optional<Awaited> ended = watch.look();
            if (ended.isPresent()) {
                return ended.orElseThrow();
            }
            if (!pause()) {
                return new Awaited(watch.last, End.STOPPED, "interrupted while it waited for the pod " + target.pod());
            }
        }
    }

    /**
     * Waits until a pod that serves is ready to be asked: its container passed its startup probe and the pod has an
     * address. Every other end is the pod's failure: one that ended, never started, or ran out of the verify's time.
     */
    Awaited awaitListening(Target target, Bounds bounds) {
        Watch watch = new Watch(target, bounds);
        while (true) {
            Optional<Awaited> ended = watch.look();
            if (ended.isPresent()) {
                return ended.orElseThrow();
            }
            if (UnitStart.isStarted(watch.last, target.firstContainer())
                    && watch.last.getStatus().getPodIP() != null) {
                return new Awaited(watch.last, End.LISTENING, "");
            }
            if (!pause()) {
                return new Awaited(watch.last, End.STOPPED, "interrupted while it waited for the pod " + target.pod());
            }
        }
    }

    /** One wait: which pod, its limits, and until when it may still be starting. */
    private final class Watch {
        private final Target target;
        private final Bounds bounds;
        private final long startBy;
        private final ImagePullWait images = new ImagePullWait(config.unitStartTimeout());
        private final CheckImageWait checkImages;
        /** The pod as it was last read, so a read that fails later does not lose what its checks had done. */
        private Pod last;

        Watch(Target target, Bounds bounds) {
            this.target = target;
            this.bounds = bounds;
            this.checkImages = new CheckImageWait(target.checks(), config.unitStartTimeout());
            this.startBy = Math.min(bounds.deadline(),
                    System.nanoTime() + config.unitStartTimeout().plus(config.sealDeadline()).toNanos());
        }

        /** How the wait ended, or empty while the pod is still at work. */
        Optional<Awaited> look() {
            Pod pod;
            try {
                pod = read(target.pod(), bounds.deadline());
            } catch (RuntimeCallFailedException unreadable) {
                // A read is tried again until the time limit, so a read that failed for good mostly failed at the limit.
                End end = bounds.isOver() ? End.TIMED_OUT : End.GONE;
                return Optional.of(new Awaited(last, end, unreadable.getMessage()));
            }
            last = pod;
            Optional<Awaited> over = over(pod, target, bounds);
            if (over.isPresent()) {
                return over;
            }
            if (checkImages.isOver(pod, System.nanoTime())) {
                return Optional.of(new Awaited(pod, End.NO_IMAGE, "the image of a check could not be pulled"));
            }
            Optional<String> reason = whyNotStarted(pod);
            return reason.isPresent() ? Optional.of(new Awaited(pod, End.NOT_STARTED, reason.orElseThrow()))
                    : Optional.empty();
        }

        private Optional<String> whyNotStarted(Pod pod) {
            // Asked of a later check too: the kubelet would try its container until the time limit of the verify.
            Optional<String> uncreatable = uncreatable(pod);
            if (uncreatable.isPresent()) {
                return uncreatable;
            }
            // A check that waits for its image has the limit of that wait, and not what is left of the pod's start.
            if (checkImages.isWaiting(pod) || UnitStart.hasStarted(pod, target.firstContainer())) {
                return Optional.empty();
            }
            return stuck(pod, images, startBy);
        }
    }

    /** The ends that need no more waiting, in the order that decides between two of them. */
    private static Optional<Awaited> over(Pod pod, Target target, Bounds bounds) {
        if (pod == null) {
            return Optional.of(new Awaited(null, End.GONE, "the pod " + target.pod() + " is gone"));
        }
        if (UnitOutcome.hasEnded(pod)) {
            boolean pastItsDeadline = UnitOutcome.DEADLINE_EXCEEDED.equals(pod.getStatus().getReason());
            return Optional.of(new Awaited(pod, pastItsDeadline ? End.TIMED_OUT : End.ENDED, ""));
        }
        if (!bounds.mayContinue().getAsBoolean()) {
            return Optional.of(new Awaited(pod, End.STOPPED, "the build may not be checked any more"));
        }
        if (bounds.isOver()) {
            return Optional.of(new Awaited(pod, End.TIMED_OUT, "the verify's time limit passed"));
        }
        return Optional.empty();
    }

    private static Optional<String> uncreatable(Pod pod) {
        Pod shown = UnitStartFailure.withoutItsRegistry(pod);
        return UnitStartFailure.configError(shown).map(error -> UnitStartFailure.detail("a container of "
                + pod.getMetadata().getName() + " cannot be created: " + error, shown, List.of()));
    }

    /** Why a pod that has not started will not: named now, long before the verify's own time limit. */
    private Optional<String> stuck(Pod pod, ImagePullWait images, long startBy) {
        String name = pod.getMetadata().getName();
        Pod shown = UnitStartFailure.withoutItsRegistry(pod);
        if (images.isOver(pod, System.nanoTime())) {
            return Optional.of(UnitStartFailure.detail("the image of a container of " + name
                    + " could not be pulled", shown, List.of()));
        }
        if (System.nanoTime() > startBy) {
            return Optional.of(UnitStartFailure.detail("the pod " + name + " did not start within "
                    + config.unitStartTimeout().plus(config.sealDeadline()), shown, List.of()));
        }
        return Optional.empty();
    }

    private Pod read(String name, long deadline) {
        return TransientReads.within(() -> client.pods().inNamespace(config.namespace()).withName(name).get(),
                deadline, "could not read the pod " + name);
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
