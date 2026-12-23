package dev.codespire.runtime.k8s;

import dev.codespire.runtime.UnitRefusedException;
import dev.codespire.runtime.EgressAttempt;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.ImageDescription;
import dev.codespire.runtime.LogChannel;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.ModelProxyReport;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.PublishEnd;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunRuntime;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.RuntimeCapabilities;
import dev.codespire.runtime.RuntimeType;
import dev.codespire.runtime.UnitNotStartedException;
import dev.codespire.runtime.VerifyRun;
import dev.codespire.runtime.VerifyUnitSpec;
import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * The Kubernetes arm of {@link RunRuntime}: a unit as two pods under default-deny network policy, and a third that
 * publishes the work of a unit that pushes, once its agent has ended
 * (docs/superpowers/specs/2026-11-28-m5-kubernetes-review-runtime-design.md). Every object is created in the one
 * configured namespace and owned by the unit's anchor ConfigMap ({@link UnitAnchor}).
 *
 * <p>It holds builds too ({@link HeldUnits}): a held build's late pod is a gate, the unit is then parked, and a permit
 * makes the pod that pushes (docs/superpowers/specs/2026-12-18-factory-on-kubernetes-step-4-design.md). A parked build
 * is checked by a verify attempt of two pods and a claim of its own ({@link VerifyUnits}).
 */
public final class KubernetesRunRuntime implements PublicationRuntime {
    static final String ANCHOR_ROLE = UnitAnchor.ROLE;
    static final String WALL_CLOCK_ANNOTATION = UnitAnchor.WALL_CLOCK_ANNOTATION;
    /** The unit pod's termination grace plus a margin for the last log read. */
    static final Duration DRAIN_WINDOW = Duration.ofSeconds(60);
    static final String CANNOT_BUILD = "kubernetes_cannot_build";
    /** The Docker arm's stop grace. */
    static final Duration STOP_GRACE = Duration.ofSeconds(5);
    static final String CANCELLED_BEFORE_START = "the run was cancelled before its unit pod was created";
    static final String CHECKPOINT_GONE = "the checkpoint this build starts from is gone: run ";
    static final String HELD = "Publication is held; ordinary teardown cannot discard run ";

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
        this.unitSalvage = new UnitSalvage(client, config, DRAIN_WINDOW);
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

    /**
     * A parked unit is found by its anchor alone, so the anchor must still be held and the claim with the agent's work
     * must still be there. An API fault is thrown, never read as a missing checkpoint.
     */
    @Override
    public boolean checkpointReadable(RunHandle handle) {
        try {
            return held.keepsItsWork(handle.runId());
        } catch (KubernetesClientException refused) {
            throw ApiServerFault.failed("read of the checkpoint of run " + handle.runId(), refused);
        }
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
        String runId = spec.runId();
        UnitRefusals.of(spec).ifPresent(reason -> {
            throw new UnitRefusedException(runId, reason);
        });
        // Once more, before any object: the run worker asked earlier, and the claim can go in between.
        CheckpointClaim.of(spec).map(Mount::run).ifPresent(this::requireCheckpoint);
        OwnerReference anchor = creating.create(spec, hold);
        if (UnitRefusals.writesToTheClaim(spec)) {
            publishing.hold(new UnitContext(spec, config, anchor));
        }
        return new RunHandle(runId, UnitNames.anchor(runId));
    }

    private void requireCheckpoint(String previousRun) {
        if (!checkpointReadable(new RunHandle(previousRun, UnitNames.anchor(previousRun)))) {
            throw UnitNotStartedException.runtime(CHECKPOINT_GONE + previousRun);
        }
    }

    /**
     * Follows the container's log from its start and returns when the stream ends, as the Docker arm does. It also
     * returns when the unit is cancelled or destroyed, and when the calling thread is interrupted.
     */
    @Override
    public void attach(RunHandle handle, LogChannel channel, Consumer<String> lines) {
        new LogFollow(client, config.namespace(), attachments).follow(handle.runId(), channel, lines);
    }

    /** The publisher pod of a run that pushes, or the gate pod of a held build. */
    @Override
    public PublishEnd publish(RunHandle handle, Consumer<String> lines) {
        return publishing.publish(handle.runId(), lines);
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
    /**
     * Every pod and every Secret go; the anchor stays, marked first, so the unit is still discoverable
     * ({@link UnitTeardown#cancel}). The publisher pod of a permit is left to its own deadline.
     */
    @Override
    public void cancel(RunHandle handle) {
        publishing.forget(handle.runId());
        teardown.cancel(handle.runId(), () -> attachments.closeAll(handle.runId()));
>>>>>>> spire-base-9cc382123615478a8ed22d7093a4ddde61ea5a86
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
        if (held.isHeld(handle.runId())) {
            throw new IllegalStateException(HELD + handle.runId());
        }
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

<<<<<<< HEAD
    @Override public boolean publicationRetained(RunHandle handle, PublicationKey binding) {
        return anchors.read(handle.runId()).flatMap(UnitAnchor::holdOf).filter(binding.value()::equals).isPresent()
                && checkpointReadable(handle);
    }

    @Override public void park(RunHandle handle) {
=======
    @Override
    public boolean hasLiveProcess(RunHandle handle) {
        return held.hasPodAtWork(handle.runId());
    }

    @Override
    public void park(RunHandle handle) {
>>>>>>> spire-base-9cc382123615478a8ed22d7093a4ddde61ea5a86
        attachments.closeAll(handle.runId());
        publishing.forget(handle.runId());
        held.park(handle.runId());
        attachments.forget(handle.runId());
    }

    @Override
    public Finalization publishHeld(RunHandle handle, PublicationKey binding, UUID permitId, RunUnitSpec publication,
                                    Consumer<String> lines, BooleanSupplier mayStart) {
        return held.publish(new HeldUnits.Request(handle, binding, permitId, publication), lines, mayStart);
    }

    @Override public void reconcileHeld(Observation request, Consumer<String> lines) {
        held.reconcile(new HeldUnits.Request(request.handle(), request.binding(), request.permitId(), request.spec()), lines);
    }

    @Override public void destroyHeld(RunHandle handle, PublicationKey binding) {
        held.release(handle, binding);
    }

    @Override
    public VerifyRun verifyHeld(RunHandle handle, PublicationKey binding, VerifyUnitSpec spec,
                                BooleanSupplier mayContinue) {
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
        return DRAIN_WINDOW;
    }

    @Override
    public Duration unitHoldWindow() {
        return VerifyUnits.holdWindow(config);
    }

    public KubernetesRuntimeConfig config() {
        return config;
    }

    @Override
    public ImageDescription describeImage(String image) {
        return images.describe(image);
    }
}
