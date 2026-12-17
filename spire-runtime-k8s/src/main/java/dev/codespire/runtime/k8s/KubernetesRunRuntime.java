package dev.codespire.runtime.k8s;

import dev.codespire.runtime.UnitNotStartedException;
import dev.codespire.runtime.UnitRefusedException;
import dev.codespire.runtime.EgressAttempt;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.ImageDescription;
import dev.codespire.runtime.LaneWork;
import dev.codespire.runtime.LogChannel;
import dev.codespire.runtime.ModelProxyReport;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunRuntime;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.runtime.RuntimeCapabilities;
import dev.codespire.runtime.RuntimeType;
import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.dsl.LogWatch;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * The Kubernetes arm of {@link RunRuntime}: a review unit as two pods under default-deny network policy
 * (docs/superpowers/specs/2026-11-28-m5-kubernetes-review-runtime-design.md). Every object is created in the one
 * configured namespace and owned by the unit's anchor ConfigMap ({@link UnitAnchor}).
 */
public final class KubernetesRunRuntime implements RunRuntime {

    static final String ANCHOR_ROLE = UnitAnchor.ROLE;

    static final String WALL_CLOCK_ANNOTATION = UnitAnchor.WALL_CLOCK_ANNOTATION;

    /** The unit pod's termination grace plus a margin for the last log read. */
    static final Duration DRAIN_WINDOW = Duration.ofSeconds(60);

    /** This arm runs read-only units: nothing here can hold a checkpoint or push one. */
    static final String CANNOT_BUILD = "kubernetes_cannot_build";

    /** The Docker arm's stop grace. */
    static final Duration STOP_GRACE = Duration.ofSeconds(5);

    static final String CANCELLED_BEFORE_START = "the run was cancelled before its unit pod was created";

    private final KubernetesClient client;

    private final KubernetesRuntimeConfig config;

    private final RegistryImageReader images;

    private final UnitAnchor anchors;

    private final UnitStart start;

    private final UnitTeardown teardown;

    private final Attachments attachments = new Attachments();

    private final UnitSalvage unitSalvage;

    private final ProxyRecords records;

    public KubernetesRunRuntime(KubernetesClient client, KubernetesRuntimeConfig config, RegistryImageReader images) {
        this.client = Objects.requireNonNull(client, "client");
        this.config = Objects.requireNonNull(config, "config");
        this.images = Objects.requireNonNull(images, "images");
        this.anchors = new UnitAnchor(client, config.namespace());
        this.start = new UnitStart(client, config);
        this.teardown = new UnitTeardown(client, config.namespace());
        this.unitSalvage = new UnitSalvage(client, config, DRAIN_WINDOW);
        this.records = new ProxyRecords(client, config.namespace());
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
    public Optional<String> refusalOf(LaneWork work) {
        return work == LaneWork.DRAFT ? Optional.empty() : Optional.of(CANNOT_BUILD);
    }

    /**
     * Refuses before any object exists; then the anchor, the Secrets, both policies, the proxy pod, and only once
     * its proxies listen the unit pod, which needs the proxy pod's IP. Returns once the agent runs.
     */
    @Override
    public RunHandle create(RunUnitSpec spec) {
        String runId = spec.runId();
        UnitRefusals.of(spec).ifPresent(reason -> {
            throw new UnitRefusedException(runId, reason);
        });
        OwnerReference anchor;
        try {
            anchor = anchors.create(spec);
        } catch (KubernetesClientException refused) {
            throw apiFailure("could not create the anchor of run " + runId, refused);
        }
        try {
            createObjects(spec, anchor);
            startUnit(spec, anchor);
        } catch (RuntimeException thrown) {
            RuntimeException failed = thrown instanceof KubernetesClientException refused
                    ? apiFailure("could not create the unit of run " + runId, refused) : thrown;
            removeAfterFailedCreate(runId, failed);
            throw failed;
        }
        dropFetchSecret(runId);
        return new RunHandle(runId, UnitNames.anchor(runId));
    }

    /**
     * A refusal reaches the run row and the worker's log by code and reason only ({@link ApiServerFault}): fabric8's own
     * exception, with the server's URL and the raw Status, is not attached.
     */
    private static UnitNotStartedException apiFailure(String headline, KubernetesClientException refused) {
        return UnitNotStartedException.runtime(headline + ": " + ApiServerFault.describe(refused));
    }

    /**
     * Whatever failed, a pod left behind may still start a paid agent, or hold the model credential, with nobody
     * attached to stop it, and a Secret left behind holds a credential. So nothing stays (M5-AC-14), unless a
     * delete was refused: then the anchor does, and the unit is discoverable. An interrupted create still deletes:
     * fabric8's blocking calls fail at once on an interrupted thread, so the flag is cleared for the deletes and set again after them.
     */
    private void removeAfterFailedCreate(String runId, RuntimeException failed) {
        boolean interrupted = Thread.interrupted();
        try {
            teardown.removeAfterFailedCreate(runId, failed);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void createObjects(RunUnitSpec spec, OwnerReference anchor) {
        String runId = spec.runId();
        for (Secret secret : UnitSecrets.of(spec, config, anchor)) {
            client.secrets().inNamespace(config.namespace()).resource(secret).create();
        }
        client.network().v1().networkPolicies().inNamespace(config.namespace())
                .resource(UnitPolicies.unit(runId, config, anchor)).create();
        client.network().v1().networkPolicies().inNamespace(config.namespace())
                .resource(UnitPolicies.proxy(runId, config, anchor)).create();
        client.pods().inNamespace(config.namespace()).resource(ProxyPod.of(spec, config, anchor)).create();
    }

    private void startUnit(RunUnitSpec spec, OwnerReference anchor) {
        String runId = spec.runId();
        String proxyIp = start.awaitProxies(runId);
        if (teardown.isCancelled(runId)) {
            throw UnitNotStartedException.runtime(CANCELLED_BEFORE_START);
        }
        client.pods().inNamespace(config.namespace())
                .resource(UnitPod.of(new UnitContext(spec, config, anchor), proxyIp)).create();
        start.awaitAgent(runId);
        // A cancel that marked the anchor while the agent started finds no unit pod to stop if this returned.
        if (teardown.isCancelled(runId)) {
            throw UnitNotStartedException.runtime(CANCELLED_BEFORE_START);
        }
    }

    /**
     * The agent starts only after the fetch has ended, so the forge credential is no longer needed. Best effort: the
     * agent runs already, and destroy deletes the Secret anyway.
     */
    private void dropFetchSecret(String runId) {
        try {
            teardown.deleteSecret(UnitNames.environmentSecret(runId, "fetch"));
        } catch (KubernetesClientException kept) {
            // Kept until destroy; failing create here would leave a running agent with no handle.
        }
    }

    /**
     * Follows the container's log from its start and returns when the stream ends, as the Docker arm does. It also
     * returns when the unit is cancelled or destroyed, and when the calling thread is interrupted.
     */
    @Override
    public void attach(RunHandle handle, LogChannel channel, Consumer<String> lines) {
        String container = channel == LogChannel.AGENT ? UnitPod.AGENT : UnitPod.PUBLISHER;
        try (LogWatch watch = client.pods().inNamespace(config.namespace())
                .withName(UnitNames.unitPod(handle.runId())).inContainer(container).watchLog()) {
            InputStream output = watch.getOutput();
            attachments.follow(handle.runId(), new Attachments.LogStream(output, () -> closeStream(output, watch)), lines);
        } catch (KubernetesClientException refused) {
            throw ApiServerFault.failed("could not follow the " + container + " log of run " + handle.runId(), refused);
        } catch (RuntimeException broken) {
            // A log watch that cannot connect fails with its HTTP client's own exception (measured: a
            // CompletionException around a connect error that names the address), not a KubernetesClientException;
            // a read that breaks fails with the transport's. Either is named by its class only.
            throw new RuntimeCallFailedException("could not follow the " + container + " log of run "
                    + handle.runId() + " (" + broken.getClass().getSimpleName() + ")");
        }
    }

    /** The watch's own close leaves the response body open, so the body is closed first. */
    private static void closeStream(InputStream output, LogWatch watch) {
        try {
            output.close();
        } catch (IOException alreadyBroken) {
            // The read ends either way; the attach has returned already.
        }
        watch.close();
    }

    /**
     * Both pods and every Secret go; the anchor stays, marked first, so the unit is still discoverable. Every delete
     * is attempted whatever failed before it; one exception at the end names every failure by code and reason.
     */
    @Override
    public void cancel(RunHandle handle) {
        String runId = handle.runId();
        teardown.cancel(runId, () -> attachments.closeAll(runId));
    }

    @Override
    public void steer(RunHandle handle, String instruction) {
        throw new UnsupportedOperationException("run " + handle.runId() + ": the Kubernetes arm cannot steer a run");
    }

    /** See {@link UnitSalvage}: waits for the unit pod's deadline plus the drain window. Deletes nothing. */
    @Override
    public Finalization salvage(RunHandle handle) {
        return unitSalvage.salvage(handle.runId());
    }

    @Override
    public Optional<String> readLog(RunHandle handle, LogChannel channel) {
        return new FinishedLog(client, config.namespace()).read(handle.runId(), channel);
    }

    /** See {@link UnitSalvage#salvageAbandoned}: never waits. */
    @Override
    public Finalization salvageAbandoned(RunHandle handle) {
        return unitSalvage.salvageAbandoned(handle.runId(), () -> cancel(handle));
    }

    @Override
    public void destroy(RunHandle handle) {
        attachments.closeAll(handle.runId());
        try {
            teardown.destroy(handle.runId());
        } catch (KubernetesClientException refused) {
            throw ApiServerFault.failed("destroy of run " + handle.runId(), refused);
        }
        attachments.forget(handle.runId());
    }

    /** Every anchor in the namespace whose name is the one its run id annotation names. */
    @Override
    public List<RunHandle> discoverUnits() {
        return anchors.discover();
    }

    /** See {@link ProxyRecords}: empty once the proxy pod is gone. */
    @Override
    public List<EgressAttempt> egressOf(RunHandle handle) {
        return records.egress(handle.runId());
    }

    /** See {@link ProxyRecords}: {@link ModelProxyReport#NONE} once the proxy pod is gone. */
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
        return config.unitHoldWindow();
    }

    /** The configuration this arm was built with, so the worker's composition root can be tested. */
    public KubernetesRuntimeConfig config() {
        return config;
    }

    @Override
    public ImageDescription describeImage(String image) {
        return images.describe(image);
    }
}
