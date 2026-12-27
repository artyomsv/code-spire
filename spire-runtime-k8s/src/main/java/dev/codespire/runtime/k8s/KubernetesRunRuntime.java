package dev.codespire.runtime.k8s;

import dev.codespire.runtime.UnitRefusedException;
import dev.codespire.runtime.EgressAttempt;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.HeldPublish;
import dev.codespire.runtime.ImageDescription;
import dev.codespire.runtime.LaneWork;
import dev.codespire.runtime.LogChannel;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.ModelProxyReport;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.PublishEnd;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.RuntimeCapabilities;
import dev.codespire.runtime.RuntimeType;
import dev.codespire.runtime.VerifyRun;
import dev.codespire.runtime.VerifyUnitSpec;
import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * The Kubernetes arm of {@link PublicationRuntime}: a unit as two pods under default-deny network policy, and a third that
 * publishes the work of a unit that pushes, once its agent has ended. Every object is in the one configured namespace and owned
 * by the unit's anchor ({@link UnitAnchor}). docs/superpowers/specs/2026-11-28-m5-kubernetes-review-runtime-design.md
 * <p>It holds builds too ({@link HeldUnits}): a held build's late pod is a gate, the unit is then parked, and a permit makes the
 * pod that pushes (docs/superpowers/specs/2026-12-18-factory-on-kubernetes-step-4-design.md). {@link VerifyUnits} checks a parked one.
 */
public final class KubernetesRunRuntime implements PublicationRuntime {
    private final KubernetesClient client;
    private final KubernetesRuntimeConfig config;
    private final RegistryImageReader images;
    private final UnitAnchor anchors;
    private final UnitCreate creating;
    private final UnitTeardown teardown;
    private final Attachments attachments = new Attachments();
    private final UnitSalvage unitSalvage;
    private final ProxyRecords records;
    private final PublishStep publishing;
    private final HeldUnits held;
    private final VerifyUnits verifying;

    public KubernetesRunRuntime(KubernetesClient client, KubernetesRuntimeConfig config, RegistryImageReader images) {
        this.client = Objects.requireNonNull(client, "client");
        this.config = Objects.requireNonNull(config, "config");
        this.images = Objects.requireNonNull(images, "images");
        HandoffStore handoff = new DiskHandoff(client, config.namespace(), config.publish());
        this.anchors = new UnitAnchor(client, config.namespace());
        this.creating = new UnitCreate(client, config, handoff);
        this.teardown = new UnitTeardown(client, config.namespace());
        this.unitSalvage = new UnitSalvage(client, config, UnitSalvage.DRAIN_WINDOW);
        this.records = new ProxyRecords(client, config.namespace());
        this.publishing = new PublishStep(client, config, handoff);
        this.held = new HeldUnits(client, config, handoff);
        this.verifying = new VerifyUnits(client, config, new VerifyPods(handoff));
    }

    @Override
    public RuntimeType type() {
        return RuntimeType.KUBERNETES;
    }

    @Override
    public RuntimeCapabilities capabilities() {
        return new RuntimeCapabilities(true, true, false, false, false, true);
    }

    @Override
    public boolean checkpointReadable(RunHandle handle) {
        return held.keepsItsWork(handle.runId());
    }

    /** Refuses before any object exists; then {@link UnitCreate}. Returns once the agent runs. */
    @Override
    public RunHandle create(RunUnitSpec spec) {
        if (UnitRefusals.isHeld(spec)) {
            throw new UnitRefusedException(spec.runId(), UnitRefusals.HELD_NEEDS_A_HOLD);
        }
        return created(spec, null);
    }

    /** As {@link #create}, with the hold on the anchor from its first moment, so no object of the unit is without it. */
    @Override
    public RunHandle createHeld(RunUnitSpec spec, PublicationKey binding) {
        Objects.requireNonNull(binding, "binding");
        if (!UnitRefusals.isHeld(spec)) {
            throw new IllegalArgumentException("only a unit with the held publisher is created held");
        }
        return created(spec, binding);
    }

    private RunHandle created(RunUnitSpec spec, PublicationKey hold) {
        UnitRefusals.require(spec);
        // Once more, before any object: the run worker asked earlier, and the claim can go in between.
        CheckpointClaim.of(spec).map(Mount::run).ifPresent(held::requireCheckpoint);
        OwnerReference anchor = creating.create(spec, hold);
        if (UnitRefusals.writesToTheClaim(spec)) {
            publishing.hold(new UnitContext(spec, config, anchor));
        }
        return new RunHandle(spec.runId(), UnitNames.anchor(spec.runId()));
    }

    /** Follows a log from its start until it ends, the unit is cancelled or destroyed, or the thread is interrupted. */
    @Override
    public void attach(RunHandle handle, LogChannel channel, Consumer<String> lines) {
        new LogFollow(client, config.namespace(), attachments).follow(handle.runId(), channel, lines);
    }

    /** The publisher pod of a run that pushes, or the gate pod of a held build. */
    @Override
    public PublishEnd publish(RunHandle handle, Map<String, String> lateEnvironment, Consumer<String> lines) {
        return publishing.publish(handle.runId(), lateEnvironment, lines);
    }

    @Override
    public PublishEnd gateAgain(RunHandle handle, Consumer<String> lines) {
        return publishing.gateAgain(handle.runId(), lines);
    }

    @Override
    public PublishEnd abandonedPublication(RunHandle handle, Consumer<String> lines) {
        return new AbandonedPublisher(client, config, Clock.systemUTC()).read(handle.runId(), lines);
    }

    @Override
    public Duration publishWindow() {
        return config.publishWindow();
    }

<<<<<<< HEAD
    @Override public void cancelRequested(RunHandle handle) {
        teardown.cancel(handle.runId(), new UnitTeardown.Sessions(publishing, attachments), PermitSparing.Reason.EXPLICIT);
    }

    @Override public void cancel(RunHandle handle) {
        teardown.cancel(handle.runId(), new UnitTeardown.Sessions(publishing, attachments), PermitSparing.Reason.WATCHDOG);
=======
    /** Pods and Secrets go, the marked anchor stays, a permit's publisher pod is left ({@link UnitTeardown#cancel}). */
    @Override
    public void cancel(RunHandle handle) {
        publishing.forget(handle.runId());
        teardown.cancel(handle.runId(), () -> attachments.closeAll(handle.runId()));
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
    }

    /** Its create reads the unit's cancel mark between its steps, so a cancel must set it for any unit. */
    @Override
    public boolean cancelsWhileCreating(RunHandle handle) {
        return true;
    }

    @Override
    public void steer(RunHandle handle, String instruction) {
        throw new UnsupportedOperationException("run " + handle.runId() + ": the Kubernetes arm cannot steer a run");
    }

    @Override
    public Finalization salvage(RunHandle handle) {
        return unitSalvage.salvage(handle.runId());
    }

    @Override
    public Optional<String> readLog(RunHandle handle, LogChannel channel) {
        return new FinishedLog(client, config.namespace()).read(handle.runId(), channel);
    }

    @Override
    public Finalization salvageAbandoned(RunHandle handle) {
        return unitSalvage.salvageAbandoned(handle.runId(), () -> cancel(handle));
    }

    /** A held unit is refused: only {@link #destroyHeld} with its binding removes the work it keeps. */
    @Override
    public void destroy(RunHandle handle) {
        held.requireNotHeld(handle.runId());
        attachments.closeAll(handle.runId());
        publishing.forget(handle.runId());
        try {
            teardown.destroy(handle.runId());
        } catch (KubernetesClientException refused) {
            throw ApiServerFault.failed("destroy of run " + handle.runId(), refused);
        }
        attachments.forget(handle.runId());
    }

    @Override
    public boolean publicationHeld(RunHandle handle) {
        return held.isHeld(handle.runId());
    }

    @Override public boolean publicationRetained(RunHandle handle, PublicationKey binding) {
        return anchors.read(handle.runId()).flatMap(UnitAnchor::holdOf).filter(binding.value()::equals).isPresent()
                && checkpointReadable(handle);
    }

    @Override
    public boolean hasLiveProcess(RunHandle handle) {
        return held.hasPodAtWork(handle.runId());
    }

    @Override
    public void park(RunHandle handle) {
        attachments.closeAll(handle.runId());
        publishing.forget(handle.runId());
        held.park(handle.runId());
        attachments.forget(handle.runId());
    }

    @Override
    public Finalization publishHeld(RunHandle handle, PublicationKey binding, UUID permitId, RunUnitSpec publication,
                                    Consumer<String> lines, BooleanSupplier mayStart) {
        return publishHeld(handle, new HeldPublish(binding, permitId, publication, lines, mayStart));
    }

    @Override
    public Finalization publishHeld(RunHandle handle, HeldPublish publish) {
        return held.publish(handle, publish);
    }

    @Override
    public boolean dropsKeptWork() {
        return true;
    }

    @Override
    public boolean dropKeptWork(RunHandle handle, PublicationKey binding) {
        return held.dropWork(handle, binding);
    }

    @Override
    public boolean takesBackPermits() {
        return true;
    }

    @Override
    public void takeBackPermit(RunHandle handle, PublicationKey binding, UUID permitId) {
        held.takeBack(handle, binding, permitId);
    }

    @Override public void reconcileHeld(Observation request, Consumer<String> lines) {
        held.reconcile(new HeldUnits.Request(request.handle(), request.binding(), request.permitId(), request.spec()), lines);
    }

    @Override public void destroyHeld(RunHandle handle, PublicationKey binding) {
        held.release(handle, binding);
    }

    @Override
    public VerifyRun verifyHeld(RunHandle handle, PublicationKey binding, VerifyUnitSpec spec, BooleanSupplier mayContinue) {
        if (!handle.runId().equals(spec.runId())) {
            throw new IllegalArgumentException(VerifyUnits.WRONG_RUN);
        }
        return verifying.run(held.requireHeld(handle, binding), spec, mayContinue);
    }

    @Override
    public void removeVerify(RunHandle handle, UUID attemptId) {
        verifying.remove(handle, attemptId);
    }

    /** Every anchor in the namespace whose name is the one its run id annotation names. */
    @Override
    public List<RunHandle> discoverUnits() {
        return anchors.discover();
    }

    @Override
    public List<EgressAttempt> egressOf(RunHandle handle) {
        return records.egress(handle.runId());
    }

    @Override
    public ModelProxyReport modelProxyOf(RunHandle handle) {
        return records.modelProxy(handle.runId());
    }

    @Override
    public Duration drainWindow() {
        return UnitSalvage.DRAIN_WINDOW;
    }

    @Override
    public Duration unitHoldWindow() {
        return VerifyUnits.holdWindow(config);
    }

    @Override
    public Duration removalWindow(LaneWork work) {
        return RemovalTimes.of(work);
    }

    public KubernetesRuntimeConfig config() {
        return config;
    }

    @Override
    public ImageDescription describeImage(String image) {
        return images.describe(image);
    }

    @Override
    public Duration describeWindow() {
        return RegistryImageReader.DESCRIBE_DEADLINE;
    }
}
