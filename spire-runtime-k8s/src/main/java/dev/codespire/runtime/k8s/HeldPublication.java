package dev.codespire.runtime.k8s;

import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.PublishEnd;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.RuntimeCallFailedException;
import io.fabric8.kubernetes.api.model.ConfigMap;
import io.fabric8.kubernetes.api.model.PersistentVolumeClaim;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Publishes a parked build with a permit. Everything it needs comes with the call or is read from the cluster: the
 * unit as it was stored, with the permit's fresh credential, and the anchor. Nothing comes from this worker's memory, so
 * a worker that never saw the build publishes it.
 *
 * <p>It never reads the unit's cancel mark. The watchdog cancels every abandoned held unit at each sweep, and that marks
 * the anchor, so a mark says nothing here. Whether the build may still publish is the caller's answer ({@code mayStart}).
 *
 * <p>The anchor carries the permit from before the pod is made. So a pod that is gone later is known to have existed, or
 * to have been about to, and no second one is made for a publication that may have pushed.
 */
final class HeldPublication {
    static final String ANOTHER_PERMIT = "The publisher instance does not match its permit";
    static final String BUILD_NOT_ENDED = "a pod of the build has not ended";
    static final String CLAIM_GONE = "the claim is gone";
    static final String CLAIM_LOST = "the claim lost its volume";
    static final String GONE_WITH_ITS_MARK = "the publisher pod was made, or was about to be, and is gone";
    static final String REVOKED = "the build was revoked while its publisher started";
    private static final String LOST = "Lost";

    /** One permit for one parked unit: its anchor as read, the permit, and the unit to publish with the permit's credential. */
    record Permit(ConfigMap anchor, UUID id, RunUnitSpec publication) {
        boolean replaces(String mark) {
            var env = publication.publisher().environment();
            return "1".equals(env.get("SPIRE_REVIEW_FIX")) && mark.equals(env.get("SPIRE_PARKED_ATTEMPT"));
        }

        String runId() {
            return publication.runId();
        }
    }

    private final KubernetesClient client;
    private final KubernetesRuntimeConfig config;
    private final UnitAnchor anchors;
    private final LatePod pods;
    private final VerifyObjects verifyLeftovers;

    HeldPublication(KubernetesClient client, KubernetesRuntimeConfig config, HandoffStore handoff) {
        this.client = client;
        this.config = config;
        this.anchors = new UnitAnchor(client, config.namespace());
        this.pods = new LatePod(client, config, handoff);
        this.verifyLeftovers = new VerifyObjects(client, config.namespace());
    }

    /** One call: where the publisher's lines go, whether the build may still publish, and when the call gives up. */
    private record Call(Consumer<String> lines, BooleanSupplier mayStart, long deadline) {
    }

    Finalization publish(Permit permit, Consumer<String> lines, BooleanSupplier mayStart) {
        Call call = new Call(lines, mayStart, System.nanoTime() + config.publishWindow().toNanos());
        LatePod.Target target = new LatePod.Target(permit.runId(), LatePublisher.PERMITTED);
        Optional<String> marked = UnitAnchor.permitOf(permit.anchor());
        if (marked.filter(permit::replaces).isPresent()) {
            // Parking removes the old writer before advertising the checkpoint.
            if (pods.podOf(target.podName(), call.deadline()) != null) throw new IllegalStateException(ANOTHER_PERMIT);
            marked = Optional.empty();
        } else if (marked.isPresent() && !marked.orElseThrow().equals(permit.id().toString())) {
            throw new IllegalStateException(ANOTHER_PERMIT);
        }
        try {
            if (marked.isPresent()) {
                return observed(target, call);
            }
            if (permit.publication().publisher().environment().containsKey("SPIRE_OBSERVE_HEAD")) {
                return Finalization.salvaged(1, "No original publisher was marked");
            }
            return created(permit, call).orElseGet(() -> followed(target, call));
        } catch (RuntimeCallFailedException unreadable) {
            // After the mark a publisher may be at work, so a read that failed is an end nobody knows.
            return PublicationEnds.of(PublishEnd.unread(unreadable.getMessage()), lines);
        }
    }

    Finalization replay(String run, Consumer<String> lines) {
        var call = new Call(lines, () -> false, System.nanoTime() + config.publishWindow().toNanos());
        return observed(new LatePod.Target(run, LatePublisher.PERMITTED), call);
    }

    /** A lost anchor cannot own the probe. Give the read its own short-lived owner. */
    void standalone(RunUnitSpec spec, Consumer<String> lines) {
        long deadline = System.nanoTime() + config.publishWindow().toNanos();
        Pod writer = pods.podOf(LatePublisher.PERMITTED.podName(spec.runId()), deadline);
        if (writer != null && !UnitOutcome.hasEnded(writer)) return;
        String id = "observe-" + UUID.randomUUID();
        var probe = new RunUnitSpec(id, spec.init(), spec.agent(), spec.publisher(), spec.enterprise(), spec.egress(),
                spec.modelProxy(), spec.memoryBytes(), spec.nanoCpus(), spec.diskBytes(), spec.wallClock(),
                spec.inputs(), spec.fetchHosts(), spec.web());
        var owner = anchors.create(probe);
        try {
            observe(new UnitContext(probe, config, owner), deadline, lines);
        } finally {
            new UnitTeardown(client, config.namespace()).destroy(id);
        }
    }

    /** Keep the writer's mark and log. A separate pod can only read, even on an older image. */
    void reconcile(Permit permit, Consumer<String> lines) {
        var env = permit.publication().publisher().environment();
        if (!env.containsKey("SPIRE_OBSERVE_HEAD") || env.containsKey("SPIRE_PERMITTED_HEAD")
                || UnitAnchor.permitOf(permit.anchor()).filter(id -> !id.equals(permit.id().toString()) && !permit.replaces(id)).isPresent()) {
            throw new IllegalArgumentException(ANOTHER_PERMIT);
        }
        long deadline = System.nanoTime() + config.publishWindow().toNanos();
        Pod writer = pods.podOf(LatePublisher.PERMITTED.podName(permit.runId()), deadline);
        if (writer != null && !UnitOutcome.hasEnded(writer)) return;
        observe(new UnitContext(permit.publication(), config, UnitAnchor.ownerOf(permit.anchor())), deadline, lines);
    }

    private void observe(UnitContext unit, long deadline, Consumer<String> lines) {
        var target = new LatePod.Target(unit.runId(), LatePublisher.OBSERVE);
        try {
            if (pods.podOf(target.podName(), deadline) == null) {
                pods.create(unit, LatePublisher.OBSERVE);
            }
            if (pods.started(target).isEmpty()) pods.ended(target, deadline, lines);
        } finally {
            pods.withdrawn(target, "The read-only observation ended");
        }
    }

    /** A repeated permit: the pod of the first call is observed, and none is made. */
    private Finalization observed(LatePod.Target target, Call call) {
        if (pods.podOf(target.podName(), call.deadline()) == null) {
            // A worker that died between the Secret and the pod left the credential behind.
            pods.dropSecret(target);
            return PublicationEnds.of(PublishEnd.unread(GONE_WITH_ITS_MARK), call.lines());
        }
        return followed(target, call);
    }

    /** Empty once pod B exists and may run; otherwise how the publication ended without it. */
    private Optional<Finalization> created(Permit permit, Call call) {
        String runId = permit.runId();
        LatePod.Target target = new LatePod.Target(runId, LatePublisher.PERMITTED);
        Optional<Finalization> refused = refusedBeforeTheMark(runId, call);
        if (refused.isPresent()) {
            return refused;
        }
        try {
            anchors.markPermit(runId, permit.id(), UnitAnchor.permitOf(permit.anchor())
                    .map(UnitAnchor.ExpectedMark::spent).orElseGet(UnitAnchor.ExpectedMark::unmarked));
            pods.create(new UnitContext(permit.publication(), config, UnitAnchor.ownerOf(permit.anchor())),
                    LatePublisher.PERMITTED);
        } catch (KubernetesClientException notMade) {
            PublishEnd end = pods.withdrawn(target,
                    "the publisher pod could not be created: " + ApiServerFault.describe(notMade));
            return Optional.of(notStarted(target, end, call.lines()));
        }
        // A revoke between the first answer and the create found no pod to stop. The seal still runs, so the
        // publisher has not started.
        if (!call.mayStart().getAsBoolean()) {
            PublishEnd end = pods.withdrawn(target, REVOKED);
            return Optional.of(end.state() == PublishEnd.State.NOT_STARTED
                    ? PublicationEnds.cancelled(call.lines()) : PublicationEnds.of(end, call.lines()));
        }
        return Optional.empty();
    }

    /** Nothing exists yet, so a read that fails here ends nothing: the permit is tried again. */
    private Optional<Finalization> refusedBeforeTheMark(String runId, Call call) {
        if (!call.mayStart().getAsBoolean()) {
            return Optional.of(PublicationEnds.cancelled(call.lines()));
        }
        try {
            Optional<String> lost = lostClaim(runId);
            if (lost.isPresent()) {
                return Optional.of(PublicationEnds.handoffLost(lost.orElseThrow(), call.lines()));
            }
            if (buildStillThere(runId, call.deadline())) {
                return Optional.of(Finalization.faulted(BUILD_NOT_ENDED));
            }
            // A verify pod that a failed removal left on another node holds the claim, and the publisher pod would
            // wait for the volume. A removal that fails here leaves the permit unmarked, so it is tried again.
            verifyLeftovers.remove(runId, null);
            return Optional.empty();
        } catch (KubernetesClientException unreadable) {
            return Optional.of(Finalization.faulted("could not read the claim of run " + runId + ": "
                    + ApiServerFault.describe(unreadable)));
        } catch (RuntimeCallFailedException unreadable) {
            return Optional.of(Finalization.faulted(unreadable.getMessage()));
        }
    }

    /** Listed, not read by name: the chart's Role may list claims and not get one. */
    private Optional<String> lostClaim(String runId) {
        for (PersistentVolumeClaim claim : client.persistentVolumeClaims().inNamespace(config.namespace())
                .withLabel(UnitNames.UNIT_LABEL, UnitNames.digest(runId)).list().getItems()) {
            if (UnitNames.handoffClaim(runId).equals(claim.getMetadata().getName())) {
                boolean lost = claim.getStatus() != null && LOST.equals(claim.getStatus().getPhase());
                return lost ? Optional.of(CLAIM_LOST) : Optional.empty();
            }
        }
        return Optional.of(CLAIM_GONE);
    }

    /** A parked unit has neither pod. One that still runs could go on writing to the claim. */
    private boolean buildStillThere(String runId, long deadline) {
        for (String name : new String[] {UnitNames.unitPod(runId), UnitNames.gatePod(runId)}) {
            Pod pod = pods.podOf(name, deadline);
            if (pod != null && !UnitOutcome.hasEnded(pod)) {
                return true;
            }
        }
        return false;
    }

    private Finalization followed(LatePod.Target target, Call call) {
        Optional<PublishEnd> early = pods.started(target);
        if (early.isEmpty()) {
            return PublicationEnds.of(pods.ended(target, call.deadline(), call.lines()), call.lines());
        }
        return notStarted(target, early.orElseThrow(), call.lines());
    }

    /** Only a pod that never started, and was deleted, leaves the permit free to be tried again. */
    private Finalization notStarted(LatePod.Target target, PublishEnd end, Consumer<String> lines) {
        if (end.state() != PublishEnd.State.NOT_STARTED) {
            return PublicationEnds.of(end, lines);
        }
        if (PublicationEnds.isClaimTrouble(end.reason())) {
            return PublicationEnds.handoffLost(end.reason(), lines);
        }
        try {
            anchors.clearPermit(target.runId());
        } catch (KubernetesClientException kept) {
            // The mark stays, so the next call finds it with no pod and ends the publication as not known. That is
            // the safe side of the two.
        }
        return PublicationEnds.of(end, lines);
    }
}
