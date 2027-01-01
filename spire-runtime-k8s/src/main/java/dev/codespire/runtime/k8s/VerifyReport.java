package dev.codespire.runtime.k8s;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.runtime.CheckTail;
import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.runtime.VerifyRun;
import io.fabric8.kubernetes.api.model.ContainerState;
import io.fabric8.kubernetes.api.model.ContainerStateTerminated;
import io.fabric8.kubernetes.api.model.ContainerStatus;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Reads what a verify's pods observed: the head the prepare container reported, and for each check its exit code, its
 * time and the end of its output. Read from the pod as it stands, before the pod is deleted.
 *
 * <p>A check's output is the agent's text. It is bounded by {@link CheckTail} and never parsed.
 */
final class VerifyReport {
    static final String UNREADABLE = "[output could not be read]";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int READ_CHARS = 8192;
    private final KubernetesClient client;
    private final String namespace;

    VerifyReport(KubernetesClient client, String namespace) {
        this.client = client;
        this.namespace = namespace;
    }

    /**
     * The checks in their order, up to the first that did not pass.
     *
     * @param timedOut whether the walk stopped at a check that the time limit ended
     * @param imageUnavailable whether the walk stopped at a check whose image could not be pulled
     */
    record Checks(List<VerifyRun.Check> checks, boolean timedOut, boolean imageUnavailable) {
        Checks(List<VerifyRun.Check> checks, boolean timedOut) {
            this(checks, timedOut, false);
        }
    }

    /**
     * A check that exited 0 passed, and the next one is read. Any other check ends the walk. It keeps its own exit code
     * unless the pod's deadline, the cluster ({@link #wasKilled}) or a delete of the pod ({@link #endedByADelete})
     * killed it: the code of a kill says nothing of the check. A check with no exit of its own is reported with none, except after a stop, which returns only what had
     * ended.
     *
     * @param awaited the checks pod as its wait left it; a pod that is gone ran nothing that can be read
     */
    Checks checks(VerifyWait.Awaited awaited, int count) {
        Pod pod = awaited.pod();
        List<VerifyRun.Check> checks = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            Optional<ContainerStatus> status = statusOf(pod, VerifyNames.check(index));
            ContainerStateTerminated ended = status.map(ContainerStatus::getState)
                    .map(ContainerState::getTerminated).orElse(null);
            Integer exit = ended == null ? null : ended.getExitCode();
            if (Integer.valueOf(0).equals(exit)) {
                checks.add(checkOf(pod, status.orElseThrow(), 0));
                continue;
            }
            if (exit != null && !wasKilled(pod, exit) && !endedByADelete(pod, ended)) {
                checks.add(checkOf(pod, status.orElseThrow(), exit));
                return new Checks(checks, false);
            }
            if (awaited.end() == VerifyWait.End.STOPPED) {
                return new Checks(checks, false);
            }
            checks.add(status.map(known -> checkOf(pod, known, null))
                    .orElseGet(() -> new VerifyRun.Check(null, 0, List.of())));
            return new Checks(checks, awaited.end() == VerifyWait.End.TIMED_OUT,
                    awaited.end() == VerifyWait.End.NO_IMAGE);
        }
        return new Checks(checks, false);
    }

    /**
     * Whether a non-zero exit is the end of a kill and not of the check. At the pod's own deadline every running check
     * is killed. When the cluster took the pod away (an eviction, a drained node, a preemption) the check's code is a
     * kill's only when it is one of a signal: a check that failed by itself before that keeps its own code.
     */
    static boolean wasKilled(Pod pod, int exit) {
        if (pod.getStatus() != null && UnitOutcome.DEADLINE_EXCEEDED.equals(pod.getStatus().getReason())) {
            return true;
        }
        boolean bySignal = exit == UnitOutcome.KILLED_BY_SIGKILL || exit == UnitOutcome.KILLED_BY_SIGTERM;
        return bySignal && PodDisruption.reasonOf(pod).isPresent();
    }

    /**
     * Whether a container ended after somebody asked for the pod's delete. The kubelet sends TERM first, and a tool that
     * handles it may exit with any code, so the time decides and not the code. The kubelet's times are whole seconds: an
     * end in the second of the request counts as the delete's.
     */
    static boolean endedByADelete(Pod pod, ContainerStateTerminated ended) {
        Optional<Instant> deadline = timeOf(pod.getMetadata().getDeletionTimestamp());
        Optional<Instant> finished = timeOf(ended.getFinishedAt());
        if (deadline.isEmpty() || finished.isEmpty()) {
            return false;
        }
        // The timestamp of a delete is its request plus the grace period.
        Long grace = pod.getMetadata().getDeletionGracePeriodSeconds();
        Instant requested = deadline.orElseThrow().minusSeconds(grace == null ? 0 : grace);
        return !finished.orElseThrow().isBefore(requested);
    }

    private VerifyRun.Check checkOf(Pod pod, ContainerStatus status, Integer exit) {
        boolean ran = status.getState() != null
                && (status.getState().getRunning() != null || status.getState().getTerminated() != null);
        List<String> tail = ran ? tail(pod.getMetadata().getName(), status.getName()) : List.of();
        return new VerifyRun.Check(exit, wallMillis(status.getState()), tail);
    }

    /** From the kubelet's own times, which are whole seconds; a check that still runs counts up to now. */
    static long wallMillis(ContainerState state) {
        if (state != null && state.getTerminated() != null) {
            Optional<Instant> finished = timeOf(state.getTerminated().getFinishedAt());
            return finished.map(end -> since(state.getTerminated().getStartedAt(), end)).orElse(0L);
        }
        if (state != null && state.getRunning() != null) {
            return since(state.getRunning().getStartedAt(), Instant.now());
        }
        return 0;
    }

    private static long since(String started, Instant end) {
        return timeOf(started).map(start -> Math.max(0, Duration.between(start, end).toMillis())).orElse(0L);
    }

    private static Optional<Instant> timeOf(String kubeletTime) {
        if (kubeletTime == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(Instant.parse(kubeletTime));
        } catch (DateTimeParseException notATime) {
            return Optional.empty();
        }
    }

    /**
     * The last lines only, asked of the API server as lines and never as bytes: a byte limit keeps the start of the
     * output, and the end names the failure.
     */
    List<String> tail(String pod, String container) {
        CheckTail tail = new CheckTail();
        try (InputStream log = client.pods().inNamespace(namespace).withName(pod).inContainer(container)
                .tailingLines(CheckTail.LINES).getLogInputStream();
                Reader reader = new InputStreamReader(log, StandardCharsets.UTF_8)) {
            char[] buffer = new char[READ_CHARS];
            int read;
            while ((read = reader.read(buffer)) >= 0) {
                tail.append(new String(buffer, 0, read));
            }
        } catch (IOException | RuntimeException unreadable) {
            return List.of(UNREADABLE);
        }
        return tail.lines();
    }

    /** The head of the last {@code prepared} line of the prepare container, only when it is a full sha. */
    Optional<String> preparedHead(String pod, String runId) {
        Optional<String> log;
        try {
            log = new FinishedLog(client, namespace)
                    .readContainer(new ContainerReport.PodContainer(pod, VerifyNames.PREPARE), runId);
        } catch (RuntimeCallFailedException unreadable) {
            return Optional.empty();
        }
        String head = null;
        for (String line : ContainerReport.linesOf(log.orElse(null))) {
            head = reportedHead(line).orElse(head);
        }
        return Optional.ofNullable(head).filter(sha -> sha.matches("[0-9a-f]{40}"));
    }

    /** What one line of the prepare container reports as prepared; a cut or foreign line reports nothing. */
    private static Optional<String> reportedHead(String line) {
        if (!line.startsWith("{")) {
            return Optional.empty();
        }
        try {
            JsonNode node = JSON.readTree(line);
            boolean prepared = "prepared".equals(node.path("event").asText());
            return prepared ? Optional.of(node.path("head").asText("")) : Optional.empty();
        } catch (IOException notJson) {
            return Optional.empty();
        }
    }

    static Optional<ContainerStatus> statusOf(Pod pod, String container) {
        for (ContainerStatus status : UnitStartFailure.statuses(pod)) {
            if (container.equals(status.getName())) {
                return Optional.of(status);
            }
        }
        return Optional.empty();
    }
}
