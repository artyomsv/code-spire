package dev.codespire.runtime.docker;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.exception.ConflictException;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.exception.NotModifiedException;
import com.github.dockerjava.api.model.Capability;
import com.github.dockerjava.api.model.Container;
import com.github.dockerjava.api.model.Frame;
import com.github.dockerjava.api.model.HostConfig;
import com.github.dockerjava.core.command.WaitContainerResultCallback;
import dev.codespire.runtime.CheckInternet;
import dev.codespire.runtime.CheckTail;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.StoreLink;
import dev.codespire.runtime.VerifyRun;
import dev.codespire.runtime.VerifyUnitSpec;
import dev.codespire.secrets.WithoutText;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * Runs verify units against held builds on the Docker daemon (M4, spec §3.1). Separate from
 * {@link DockerRunRuntime} because it is one responsibility with its own failure modes; it shares that
 * class's labels, names and hardening so a hold, a cancel and {@code destroyHeld} reach every resource here.
 */
final class DockerVerifyUnits {
    private static final System.Logger LOG = System.getLogger(DockerVerifyUnits.class.getName());
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int PREPARE_CHECKPOINT_MISSING = 3;
    private static final VerifyRun.Check NEVER_RAN = new VerifyRun.Check(null, 0, List.of());

    private final DockerRunRuntime runtime;
    private final DockerClient client;
    private final DockerRunNetworks networks;
    /** How this attempt's checks reach the network; one instance runs one attempt. Prepare is never behind it. */
    private DockerCheckReach reach = DockerCheckReach.AS_INSTALLED;

    DockerVerifyUnits(DockerRunRuntime runtime, DockerClient client, DockerRunNetworks networks) {
        this.runtime = runtime;
        this.client = client;
        this.networks = networks;
    }

    /**
     * Opens what the checks' internet setting asks for; the network and the proxy carry the attempt's labels.
     *
     * @return empty when the attempt may not go on; no check may run then
     */
    private Optional<DockerCheckReach> reachOf(VerifyUnitSpec spec, Map<String, String> labels, BooleanSupplier mayContinue) {
        CheckInternet internet = spec.internet();
        if (!internet.throughAProxy()) {
            return Optional.of(internet.kind() == CheckInternet.Kind.CLOSED ? DockerCheckReach.CLOSED : DockerCheckReach.AS_INSTALLED);
        }
        runtime.ensureImage(networks.image());
        return networks.openForChecks(new DockerRunNetworks.ForChecks(attemptName(spec.runId(), spec.attemptId()),
                internet.proxy(), spec.enterprise(), mayContinue), labels).map(DockerCheckReach::through);
    }

    private static String attemptName(String runId, UUID attemptId) {
        return DockerRunRuntime.volumeName(runId, VerifyUnitSpec.VOLUME_PREFIX + attemptId);
    }

    /** One wait's outcome: the exit code, or null with whether the time limit (rather than a start failure) ended it. */
    private record Exit(Integer code, boolean timedOut) {}

    VerifyRun run(RunHandle handle, PublicationKey binding, VerifyUnitSpec spec, BooleanSupplier mayContinue) {
        if (!handle.runId().equals(spec.runId())) throw new IllegalArgumentException("A verify must name its retained run");
        if (StoreLink.isIn(spec.prepare())) runtime.requireOnly(binding, handle); // Nothing of the build has to be here.
        else runtime.requireHeldAndStopped(handle, binding, "Verify");
        long deadline = System.nanoTime() + spec.timeout().toNanos();
        Map<String, String> labels = labels(spec, binding);
        runtime.ensureImage(spec.prepare().image()); // Before the question: a pull can take minutes.
        if (!mayContinue.getAsBoolean()) return new VerifyRun(null, VerifyRun.Prepare.FAILED, List.of(), false);
        createVolume(spec, labels);

        String prepareId = prepareContainer(spec, labels);
        // Whoever takes the check over removes what it finds. After this answer that is also this container, and then its
        // start fails; what was made later never starts, and this worker removes it.
        if (!mayContinue.getAsBoolean()) return new VerifyRun(null, VerifyRun.Prepare.FAILED, List.of(), false);
        Exit prepared = runToExit(prepareId, deadline);
        if (prepared.code() == null) return new VerifyRun(null, VerifyRun.Prepare.FAILED, List.of(), prepared.timedOut());
        if (prepared.code() == PREPARE_CHECKPOINT_MISSING) return new VerifyRun(null, VerifyRun.Prepare.CHECKPOINT_MISSING, List.of(), false);
        String head = preparedHead(prepareId);
        if (prepared.code() != 0 || head == null) return new VerifyRun(null, VerifyRun.Prepare.FAILED, List.of(), false);
        return runChecks(spec, labels, head, deadline, mayContinue);
    }

    private VerifyRun runChecks(VerifyUnitSpec spec, Map<String, String> labels, String head, long deadline, BooleanSupplier mayContinue) {
        try {
            Optional<DockerCheckReach> opened = reachOf(spec, labels, mayContinue);
            if (opened.isEmpty()) return new VerifyRun(head, VerifyRun.Prepare.PREPARED, List.of(), false);
            reach = opened.orElseThrow();
        } catch (RuntimeException noNetwork) {
            LOG.log(System.Logger.Level.WARNING, "the network of the checks of " + spec.runId() + " could not be made", noNetwork);
            return new VerifyRun(head, VerifyRun.Prepare.PREPARED, List.of(NEVER_RAN), false);
        }
        return runEach(new Attempt(spec, labels, deadline, mayContinue), head);
    }

    /** What every check of one attempt needs. */
    private record Attempt(VerifyUnitSpec spec, Map<String, String> labels, long deadline, BooleanSupplier mayContinue) {}

    private VerifyRun runEach(Attempt attempt, String head) {
        VerifyUnitSpec spec = attempt.spec();
        DockerCheckImages images = new DockerCheckImages(client, runtime.registryCredential().orElse(null), spec.pull());
        List<VerifyRun.Check> checks = new ArrayList<>();
        for (int index = 0; index < spec.checks().size() && attempt.mayContinue().getAsBoolean(); index++) {
            long started = System.nanoTime();
            // Before the container, which would pull it with the login of the deployment.
            DockerCheckImages.Answer image = images.fetch(spec.checks().get(index).image(), attempt.deadline());
            Optional<String> id = image == DockerCheckImages.Answer.HERE ? created(attempt, index) : Optional.empty();
            if (id.isEmpty()) {
                checks.add(NEVER_RAN);
                LOG.log(System.Logger.Level.WARNING, "verify check " + index + " of " + spec.runId() + " has no container; its image: " + image);
                VerifyRun ended = new VerifyRun(head, VerifyRun.Prepare.PREPARED, checks, image == DockerCheckImages.Answer.OUT_OF_TIME);
                return image == DockerCheckImages.Answer.UNAVAILABLE ? ended.withImageUnavailable() : ended;
            }
            if (!attempt.mayContinue().getAsBoolean()) break; // As before the start of the prepare container; its image may have been pulled.
            Exit exit = runToExit(id.orElseThrow(), attempt.deadline());
            checks.add(new VerifyRun.Check(exit.code(), Duration.ofNanos(System.nanoTime() - started).toMillis(), tailOf(id.orElseThrow())));
            if (exit.timedOut()) return new VerifyRun(head, VerifyRun.Prepare.PREPARED, checks, true);
            if (exit.code() == null || exit.code() != 0) break;
        }
        return new VerifyRun(head, VerifyRun.Prepare.PREPARED, checks, false);
    }

    /** @return empty when it could not be created */
    private Optional<String> created(Attempt attempt, int index) {
        VerifyUnitSpec spec = attempt.spec();
        try {
            return Optional.of(checkContainer(spec, index, attempt.labels()));
        } catch (RuntimeException notCreated) {
            // The daemon names the image in its answer, and with it the registry that an administrator saved.
            Throwable shown = spec.pull() == null ? notCreated : WithoutText.of(notCreated);
            LOG.log(System.Logger.Level.WARNING, "verify check " + index + " of " + spec.runId() + " could not be created", shown);
            return Optional.empty();
        }
    }

    /** Its containers name it. A check makes the first one within moments of its volume. */
    List<UUID> attemptsHere(RunHandle handle) {
        return client.listContainersCmd().withShowAll(true)
                .withLabelFilter(Map.of(DockerRunRuntime.RUN_ID_LABEL, handle.runId(),
                        DockerRunRuntime.ROLE_LABEL, DockerRunRuntime.VERIFY))
                .exec().stream().map(container -> UUID.fromString(container.getLabels().get(DockerRunRuntime.VERIFY_ATTEMPT_LABEL)))
                .distinct().toList();
    }

    void remove(RunHandle handle, UUID attemptId) {
        for (Container container : client.listContainersCmd().withShowAll(true)
                .withLabelFilter(Map.of(DockerRunRuntime.RUN_ID_LABEL, handle.runId(),
                        DockerRunRuntime.VERIFY_ATTEMPT_LABEL, attemptId.toString())).exec()) {
            try { client.removeContainerCmd(container.getId()).withForce(true).exec(); }
            catch (NotFoundException gone) { /* idempotent removal */ }
        }
        try { client.removeVolumeCmd(attemptName(handle.runId(), attemptId)).exec(); }
        catch (NotFoundException gone) { /* idempotent removal */ }
        // The attempt's own network, when its checks had a proxy: free once the containers above are gone.
        try { client.removeNetworkCmd(attemptName(handle.runId(), attemptId) + "-net").exec(); }
        catch (NotFoundException gone) { /* no network, or already removed */ }
    }

    private static Map<String, String> labels(VerifyUnitSpec spec, PublicationKey binding) {
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put(DockerRunRuntime.RUN_ID_LABEL, spec.runId());
        // The hold label is what keeps requireHeld, publishHeld and destroyHeld accepting this run's resources. A cancel
        // finds a check of a build that has no unit here by it too.
        labels.put(DockerRunRuntime.PUBLICATION_HOLD_LABEL, binding.value());
        labels.put(DockerRunRuntime.ROLE_LABEL, DockerRunRuntime.VERIFY);
        labels.put(DockerRunRuntime.VERIFY_ATTEMPT_LABEL, spec.attemptId().toString());
        return labels;
    }

    private void createVolume(VerifyUnitSpec spec, Map<String, String> labels) {
        String name = DockerRunRuntime.volumeName(spec.runId(), spec.volume());
        try { client.inspectVolumeCmd(name).exec(); }
        catch (NotFoundException absent) { client.createVolumeCmd().withName(name).withLabels(labels).exec(); }
    }

    /** Prepare runs this project's own code, so it gets no agent /tmp. */
    private String prepareContainer(VerifyUnitSpec spec, Map<String, String> labels) {
        return createContainer(spec, spec.prepare(), labels, "prepare", hostOf(spec, spec.prepare()));
    }

    /** A check runs code the agent wrote, so it gets the agent's bounded /tmp. */
    private String checkContainer(VerifyUnitSpec spec, int index, Map<String, String> labels) {
        // The daemon makes an absent volume anew and empty, and a check that fails there says nothing of the code: another
        // user of the build removed the attempt between two containers. Not found is "could not be created".
        client.inspectVolumeCmd(DockerRunRuntime.volumeName(spec.runId(), spec.volume())).exec();
        ContainerSpec check = spec.checks().get(index);
        HostConfig host = hostOf(spec, check).withPidsLimit(runtime.agentTaskLimit()).withTmpFs(Map.of(DockerRunRuntime.TMPFS_MOUNT, DockerRunRuntime.TMPFS_OPTIONS + spec.diskBytes()));
        if (reach.networkMode() != null) host.withNetworkMode(reach.networkMode());
        return createContainer(spec, check, labels, "check-" + index, host);
    }

    private static HostConfig hostOf(VerifyUnitSpec spec, ContainerSpec container) {
        return HostConfig.newHostConfig()
                .withBinds(DockerRunRuntime.bindsOf(spec.runId(), spec.enterprise().mounts(), container))
                .withMemory(spec.memoryBytes())
                .withNanoCPUs(spec.nanoCpus())
                .withPidsLimit(TaskLimits.STANDARD)
                .withSecurityOpts(List.of("no-new-privileges"))
                .withCapDrop(Capability.ALL)
                .withAutoRemove(false);
    }

    /**
     * Named per attempt and role, so a second observer or a restart finds the same container instead of a twin. Its image is
     * here already: nothing is pulled at this point, where the login of the deployment would be used.
     */
    private String createContainer(VerifyUnitSpec spec, ContainerSpec container, Map<String, String> labels, String suffix, HostConfig host) {
        String name = DockerRunRuntime.volumeName(spec.runId(), spec.volume() + "-" + suffix);
        try { return client.inspectContainerCmd(name).exec().getId(); }
        catch (NotFoundException absent) { /* created below */ }
        List<String> env = new ArrayList<>();
        container.environment().forEach((key, value) -> env.add(key + "=" + value));
        // What the container's place on the network asks for. Prepare is created while the reach is still "as
        // installed", so it keeps the deployment's whole environment.
        reach.deployment().apply(spec.enterprise()).forEach((key, value) -> env.add(key + "=" + value));
        // The verify volume is the working directory, whatever the image's WORKDIR: "./gradlew check" means this tree.
        var create = client.createContainerCmd(container.image()).withName(name).withCmd(container.argv())
                .withWorkingDir(VerifyUnitSpec.WORKSPACE_PATH)
                .withEnv(env).withLabels(labels).withHostConfig(host);
        if (container.entrypoint() != null) create.withEntrypoint(container.entrypoint());
        try { return create.exec().getId(); }
        catch (ConflictException raced) { return client.inspectContainerCmd(name).exec().getId(); }
    }

    private Exit runToExit(String id, long deadline) {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) return new Exit(null, true);
        try { client.startContainerCmd(id).exec(); }
        catch (NotModifiedException alreadyStarted) { /* a second observer */ }
        catch (RuntimeException notStarted) {
            LOG.log(System.Logger.Level.WARNING, "verify container " + id + " could not start", notStarted);
            return new Exit(null, false);
        }
        try {
            // Rounded UP: a wait that ends a fraction early would read as "not timed out" while the check still runs.
            long seconds = Math.max(1, (remaining + 999_999_999L) / 1_000_000_000L);
            return new Exit(client.waitContainerCmd(id).exec(new WaitContainerResultCallback()).awaitStatusCode(seconds, TimeUnit.SECONDS), false);
        } catch (RuntimeException notFinished) {
            runtime.killQuietly(id);
            return new Exit(null, System.nanoTime() >= deadline);
        }
    }

    /** The head of the last {@code prepared} line, only when it is a full sha. */
    private String preparedHead(String id) {
        String head = null;
        try {
            for (String line : runtime.logLinesOf(id)) {
                if (!line.startsWith("{")) continue;
                JsonNode node = JSON.readTree(line);
                if ("prepared".equals(node.path("event").asText())) head = node.path("head").asText("");
            }
        } catch (IOException unreadable) {
            return null;
        }
        return head != null && head.matches("[0-9a-f]{40}") ? head : null;
    }

    /** The last lines of a check's output, bounded in lines, line length and total size: the agent controls it. */
    List<String> tailOf(String id) {
        CheckTail log = new CheckTail();
        ResultCallback.Adapter<Frame> callback = new ResultCallback.Adapter<>() {
            @Override public void onNext(Frame frame) {
                log.append(new String(frame.getPayload(), StandardCharsets.UTF_8));
            }
        };
        try (ResultCallback.Adapter<Frame> stream = client.logContainerCmd(id).withStdOut(true).withStdErr(true)
                .withTail(CheckTail.LINES).exec(callback)) {
            stream.awaitCompletion();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException unreadable) {
            return List.of("[output could not be read]");
        }
        return log.lines();
    }
}
