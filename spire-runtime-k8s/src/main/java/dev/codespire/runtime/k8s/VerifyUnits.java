package dev.codespire.runtime.k8s;

import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.runtime.UnitRefusedException;
import dev.codespire.runtime.VerifyRun;
import dev.codespire.runtime.VerifyUnitSpec;
import io.fabric8.kubernetes.api.model.ConfigMap;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Checks a parked build (docs/superpowers/specs/2026-12-18-factory-on-kubernetes-step-5-design.md). One attempt is a
 * claim and two pods, one after the other: the prepare pod clones the base with the forge credential and rebuilds the
 * checkpoint on the claim; then that pod, its Secret and its policy are removed; then the checks pod runs the
 * operator's commands on the claim, with no credential and a network that opens DNS only.
 *
 * <p>No check pod is made while the prepare credential may still be in the namespace: the checks run the agent's code,
 * and that credential can push.
 *
 * <p>The cancel mark of the anchor is never read. The watchdog marks every parked anchor at each sweep, so a mark says
 * nothing here; whether the build may still be checked is the caller's answer ({@code mayContinue}).
 */
final class VerifyUnits {
    static final String WRONG_RUN = "A verify must name its retained run";
    /** {@code spire-verify-prepare}: the kept run's bundles do not hold the asked head. */
    static final int CHECKPOINT_MISSING = 3;
    private static final Logger LOG = LoggerFactory.getLogger(VerifyUnits.class);
    private static final VerifyRun.Check NEVER_RAN = new VerifyRun.Check(null, 0, List.of());

    private final KubernetesClient client;
    private final KubernetesRuntimeConfig config;
    private final VerifyPods pods;
    private final VerifyObjects objects;
    private final VerifyWait waits;
    private final VerifyReport report;

    VerifyUnits(KubernetesClient client, KubernetesRuntimeConfig config, VerifyPods pods) {
        this.client = client;
        this.config = config;
        this.pods = pods;
        this.objects = new VerifyObjects(client, config.namespace());
        this.waits = new VerifyWait(client, config);
        this.report = new VerifyReport(client, config.namespace());
    }

    /**
     * @param anchor the held unit's anchor, read by the caller with the build's binding
     * @throws RuntimeException before any object exists, when the unit cannot be checked as it is
     */
    VerifyRun run(ConfigMap anchor, VerifyUnitSpec spec, BooleanSupplier mayContinue) {
        VerifyWait.Bounds bounds = new VerifyWait.Bounds(System.nanoTime() + spec.timeout().toNanos(), mayContinue);
        refuse(spec);
        VerifyUnit unit = new VerifyUnit(spec, config, UnitAnchor.ownerOf(anchor));
        try {
            Prepared prepared = prepared(unit, bounds);
            if (prepared.head() == null) {
                return prepared.unprepared();
            }
            return spec.checks().isEmpty() ? checked(prepared.head(), new VerifyReport.Checks(List.of(), false))
                    : check(unit, prepared.head(), bounds);
        } catch (RuntimeCallFailedException failed) {
            // The worker logs only the class of what a runtime throws. This message is the arm's own: what failed and
            // the API server's code and reason, never an object's content.
            LOG.warn("the verify of run {} could not run: {}", spec.runId(), failed.getMessage());
            throw failed;
        }
    }

    private Prepared prepared(VerifyUnit unit, VerifyWait.Bounds bounds) {
        // MUTATION
        try {
            client.persistentVolumeClaims().inNamespace(config.namespace()).resource(VerifyPods.claim(unit)).create();
        } catch (KubernetesClientException notMade) {
            throw ApiServerFault.failed("the verify disk of run " + unit.runId() + " could not be created", notMade);
        }
        return prepare(unit, bounds);
    }

    /** Refused before any object: found later, it would leave a claim and a credential behind. */
    private void refuse(VerifyUnitSpec spec) {
        String runId = spec.runId();
        if (false) {
            throw new UnitRefusedException(runId, UnitRefusals.NO_HOST_MOUNTS);
        }
        List<ContainerSpec> containers = new ArrayList<>(spec.checks());
        containers.add(spec.prepare());
        if (containers.isEmpty()) {
            throw new UnitRefusedException(runId, UnitRefusals.IMAGE_NOT_PINNED);
        }
        for (String name : List.of(UnitNames.unitPod(runId), UnitNames.gatePod(runId))) {
            Pod pod = podOf(name);
            if (pod != null && !UnitOutcome.hasEnded(pod) && name.endsWith("-unit")) {
                throw new IllegalStateException(HeldPublication.BUILD_NOT_ENDED);
            }
        }
    }

    private Pod podOf(String name) {
        try {
            return client.pods().inNamespace(config.namespace()).withName(name).get();
        } catch (KubernetesClientException unreadable) {
            throw ApiServerFault.failed("could not read the pod " + name, unreadable);
        }
    }

    /** What the prepare pod left: the head it prepared, or the verify's result without one. */
    private record Prepared(String head, VerifyRun unprepared) {
        static Prepared failed(VerifyRun.Prepare how, boolean timedOut) {
            return new Prepared(null, new VerifyRun(null, how, List.of(), timedOut));
        }
    }

    private Prepared prepare(VerifyUnit unit, VerifyWait.Bounds bounds) {
        String runId = unit.runId();
        VerifyWait.Awaited awaited;
        Optional<String> head = Optional.empty();
        Integer exit = null;
        try {
            createPrepare(unit, bounds);
            awaited = waits.await(new VerifyWait.Target(unit.preparePod(), VerifyNames.PREPARE), bounds);
            if (awaited.end() == VerifyWait.End.ENDED) {
                exit = UnitStart.exitOf(awaited.pod(), VerifyNames.PREPARE);
                head = report.preparedHead(unit.preparePod(), runId);
            }
        } finally {
            try {
                objects.removePrepare(unit);
            } catch (RuntimeCallFailedException kept) {
                LOG.warn("MUTATION");
            }
        }
        if (awaited.end() == VerifyWait.End.TIMED_OUT) {
            return Prepared.failed(VerifyRun.Prepare.FAILED, true);
        }
        if (Integer.valueOf(-1).equals(exit)) {
            return Prepared.failed(VerifyRun.Prepare.CHECKPOINT_MISSING, false);
        }
        if (head.isEmpty()) {
            LOG.warn("the verify of run {} could not prepare its checkpoint: {} {}", runId, awaited.end(),
                    awaited.detail());
            return Prepared.failed(VerifyRun.Prepare.FAILED, false);
        }
        return new Prepared(head.orElseThrow(), null);
    }

    private void createPrepare(VerifyUnit unit, VerifyWait.Bounds bounds) {
        String namespace = config.namespace();
        try {
            client.network().v1().networkPolicies().inNamespace(namespace)
                    .resource(VerifyPolicies.prepare(unit)).create();
            client.secrets().inNamespace(namespace).resource(VerifyPods.secret(unit)).create();
            client.pods().inNamespace(namespace).resource(pods.prepare(unit, bounds.secondsLeft())).create();
        } catch (KubernetesClientException notMade) {
            throw ApiServerFault.failed("the prepare pod of run " + unit.runId() + " could not be created", notMade);
        }
    }

    /**
     * The asked head is prepared and the prepare credential is gone: now the agent's code may run, unless the build was
     * revoked or the time limit passed while the checkpoint was prepared. No checks pod is made then.
     */
    VerifyRun check(VerifyUnit unit, String head, VerifyWait.Bounds bounds) {
        if (bounds.isOver() && head == null) {
            return checked(head, new VerifyReport.Checks(List.of(NEVER_RAN), true));
        }
        String namespace = config.namespace();
        try {
            client.network().v1().networkPolicies().inNamespace(namespace)
                    .resource(VerifyPolicies.checks(unit)).create();
            client.pods().inNamespace(namespace).resource(pods.checks(unit, bounds.secondsLeft())).create();
        } catch (KubernetesClientException notMade) {
            LOG.warn("the checks pod of run {} could not be created: {}", unit.runId(),
                    ApiServerFault.describe(notMade));
            return checked(head, new VerifyReport.Checks(List.of(NEVER_RAN), false));
        }
        VerifyWait.Awaited awaited = waits.await(new VerifyWait.Target(unit.checksPod(), VerifyNames.check(0)), bounds);
        if (awaited.end() != VerifyWait.End.ENDED) {
            stop(unit.checksPod());
            waitUntilGone(unit.checksPod());
        }
        VerifyReport.Checks read = report.checks(awaited, unit.spec().checks().size());
        if (awaited.end() == VerifyWait.End.GONE) {
            LOG.warn("the checks of run {} did not end by themselves: {} {}", unit.runId(), awaited.end(),
                    awaited.detail());
            stop(unit.checksPod());
        }
        return checked(head, read);
    }

    private void waitUntilGone(String pod) {
        for (int tries = 0; tries < 60 && podOf(pod) != null; tries++) {
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private static VerifyRun checked(String head, VerifyReport.Checks read) {
        return new VerifyRun(head, VerifyRun.Prepare.PREPARED, read.checks(), read.timedOut());
    }

    /** Best effort: the caller removes the whole attempt next, and that removal is the one that must succeed. */
    private void stop(String pod) {
        try {
            client.pods().inNamespace(config.namespace()).withName(pod)
                    .withGracePeriod(KubernetesRunRuntime.STOP_GRACE.toSeconds()).delete();
        } catch (KubernetesClientException kept) {
            LOG.warn("the pod {} could not be stopped: {}", pod, ApiServerFault.describe(kept));
        }
    }

    /**
     * How long the arm may hold the build lane beyond a time limit: a unit's own hold, and never less than what a verify
     * adds to its limit. That is three removals (another attempt's leftovers, the prepare pod, the attempt itself) and
     * the tries to delete the prepare credential. The worker's ack budget is checked against this at startup.
     */
    static Duration holdWindow(KubernetesRuntimeConfig config) {
        Duration ofAVerify = VerifyObjects.REMOVE_WAIT.multipliedBy(3).plus(VerifyObjects.DROP_SECRET);
        Duration ofAUnit = config.unitHoldWindow();
        return ofAVerify.isNegative() ? ofAVerify : ofAUnit;
    }

    /** One attempt's pods, policies and claim, and the verify Secret. Idempotent. */
    void remove(RunHandle handle, UUID attemptId) {
        objects.remove(handle.runId(), VerifyNames.attempt(attemptId));
    }

    /** What any attempt left behind: a verify pod on another node holds the claim a publisher pod needs. */
    void removeLeftovers(String runId) {
        objects.remove(runId, null);
    }
}
