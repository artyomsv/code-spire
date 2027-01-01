package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.runtime.CheckInternet;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.VerifyUnitSpec;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;

/**
 * The units that follow a held build ({@link RunUnitBuilder} builds the build itself): the verify unit for one attempt
 * against its checkpoint, and the publication that pushes it once a permit is granted. Neither runs a harness, so
 * neither decrypts a harness key.
 */
@ApplicationScoped
public class HeldUnitSuccessors {

    /** The same publisher image {@link RunUnitBuilder} gives a build: verify's prepare container runs in it. */
    @ConfigProperty(name = "spire.run.publisher-image")
    String publisherImage;

    String observerImage() { return publisherImage; }

    /** A verify may not ask for more than a run may: the channel's ack budget is sized to this. */
    @ConfigProperty(name = "spire.run.max-wall-clock-seconds")
    long maxWallClockSeconds;

    /** Off means the deployment has no egress proxy, so checks that need one of their own are refused. */
    @ConfigProperty(name = "spire.run.egress.mode")
    EgressPolicy.Mode egressMode = EgressPolicy.Mode.OFF;

    @Inject
    Credentials credentials;

    @Inject
    AgentLimits limits = new AgentLimits();

    @Inject
    EnterpriseEnvironmentConfig enterprise;

    @Inject
    StoredReads reads;

    /**
     * The verify unit for one attempt against a held build (M4, spec §3.1): a prepare container in the publisher
     * image with the build's own read credential, and one container per check in the build's agent image with
     * no credential and only the new verify volume mounted. What the checks may reach is the repository's internet
     * setting, as the build's plan gate approved it.
     *
     * @throws IllegalArgumentException when a check has tools: then it has an image of its own
     */
    public VerifyUnitSpec verifyUnit(RunCommand.ExecuteWorkRun held, RunCommand.VerifyWork command) {
        return verifyUnit(held, command, CheckImages.Resolved.agentOnly(command, held.execution().agentImage()));
    }

    /**
     * Checked before the images of the checks are made too: that takes its time from the same limit. This is what makes an
     * older version refuse a check with tools ({@link RunCommand.VerifyWork#forImageMakers()}), so it stays before any container.
     */
    void requireTimeLimit(RunCommand.VerifyWork command) {
        if (command.hasNoLimit() || isOverMaximum(command.limitSeconds(), maxWallClockSeconds)) {
            throw new IllegalArgumentException("the verify time limit of " + command.limitSeconds()
                    + "s is over this worker's spire.run.max-wall-clock-seconds (" + maxWallClockSeconds + ")");
        }
    }

    /** The whole rule of the released versions, which know nothing of tools. */
    static boolean isOverMaximum(long seconds, long maximum) {
        return seconds > maximum;
    }

    /** The same unit, whose checks run in these images. */
    VerifyUnitSpec verifyUnit(RunCommand.ExecuteWorkRun held, RunCommand.VerifyWork command, CheckImages.Resolved images) {
        if (!held.runId().equals(command.runId()) || !held.work().equals(command.work())) {
            throw new IllegalArgumentException("A verify must name the held build it checks");
        }
        requireTimeLimit(command);
        RunCommand.ExecuteRun execution = held.execution();
        String volume = VerifyUnitSpec.VOLUME_PREFIX + command.attemptId();
        ContainerSpec prepare = prepare(execution, command, Mount.writable(volume, VerifyUnitSpec.WORKSPACE_PATH));
        List<ContainerSpec> checks = IntStream.range(0, command.commands().size())
                .mapToObj(index -> new ContainerSpec(images.images().get(index), List.of(command.commands().get(index)), Map.of(),
                        List.of(Mount.writable(volume, VerifyUnitSpec.WORKSPACE_PATH)), List.of("/bin/sh", "-c")))
                .toList();
        // From the build's own approved setting, never from its unit: a unit carries no web proxy for "off", and none
        // when its agent has no model proxy.
        CheckInternet internet = new AgentInternetAccess(execution.agentInternet())
                .forChecks(command.runId(), egressMode);
        return new VerifyUnitSpec(command.runId(), command.attemptId(), prepare, checks, enterprise.environment(),
                limits.memoryBytes(), limits.nanoCpus(), RunUnitBuilder.DISK_BYTES,
                Duration.ofSeconds(command.limitSeconds())).withInternet(internet).withPull(images.pull());
    }

    /** It rebuilds the checkpoint from the build's disk, or from a build store, and then it mounts no disk of the build. */
    private ContainerSpec prepare(RunCommand.ExecuteRun execution, RunCommand.VerifyWork command, Mount workspace) {
        Map<String, String> environment = prepareEnvironment(execution, command);
        List<String> argv = List.of("spire-verify-prepare");
        Optional<Map<String, String>> stored =
                reads.forCheck(command.runId(), Duration.ofSeconds(command.limitSeconds()));
        if (stored.isEmpty()) {
            return new ContainerSpec(publisherImage, argv, environment,
                    List.of(Mount.readOnly(RunUnitBuilder.HANDOFF, "/handoff"), workspace));
        }
        return new ContainerSpec(publisherImage, argv, fromStore(environment, stored.orElseThrow()), List.of(workspace));
    }

    private static Map<String, String> fromStore(Map<String, String> environment, Map<String, String> stored) {
        Map<String, String> reading = new HashMap<>(environment);
        reading.putAll(stored);
        reading.put("SPIRE_HANDOFF_DIR", StoredReads.HANDOFF_PATH);
        return reading;
    }

    private Map<String, String> prepareEnvironment(RunCommand.ExecuteRun execution, RunCommand.VerifyWork command) {
        Credentials.Scm scm = credentials.scm(execution.runId(), execution.scmCredential());
        Map<String, String> prepareEnv = new LinkedHashMap<>();
        prepareEnv.put("SPIRE_REMOTE_URI", execution.remoteUri());
        prepareEnv.put("SPIRE_BASE_COMMIT", execution.baseCommit());
        prepareEnv.put("SPIRE_CLONE_USERNAME", scm.readUsername());
        prepareEnv.put("SPIRE_CLONE_SECRET", scm.readSecret());
        prepareEnv.put("SPIRE_CHECKPOINT_HEAD", command.head());
        prepareEnv.put("SPIRE_HANDOFF_DIR", "/handoff");
        prepareEnv.put("SPIRE_WORKSPACE_DIR", VerifyUnitSpec.WORKSPACE_PATH);
        prepareEnv.put("SPIRE_BUNDLE_MAX_BYTES", Long.toString(RunUnitBuilder.BUNDLE_MAX_BYTES));
        return Map.copyOf(prepareEnv);
    }

    /** Reuse the retained unit's topology; decrypt only the current SCM credential, never a harness key. */
    public RunUnitSpec publication(RunUnitSpec held, RunCommand.ExecuteWorkRun original,
                                   RunCommand.PublishWorkRun request) {
        Map<String, String> environment = publicationEnvironment(held, original, request);
        Optional<Map<String, String>> stored = reads.forPublisher(request.runId(), request.permit().expiresAt());
        return stored.isEmpty() ? publishing(held, environment, held.publisher().mounts())
                : publishing(held, fromStore(environment, stored.orElseThrow()), List.of());
    }

    /**
     * {@link #publication} with no way to the build, for a permit whose link could not be made. It must never start: it is
     * only good to find the publisher that an earlier call started.
     */
    RunUnitSpec withoutItsBuild(RunUnitSpec held, RunCommand.ExecuteWorkRun original, RunCommand.PublishWorkRun request) {
        return publishing(held, publicationEnvironment(held, original, request), List.of());
    }

    private static RunUnitSpec publishing(RunUnitSpec held, Map<String, String> environment, List<Mount> mounts) {
        return held.withPublisher(new ContainerSpec(held.publisher().image(), List.of("spire-publish-permitted"),
                environment, mounts));
    }

    private Map<String, String> publicationEnvironment(RunUnitSpec held, RunCommand.ExecuteWorkRun original,
                                                       RunCommand.PublishWorkRun request) {
        if (!held.runId().equals(request.runId()) || !original.runId().equals(request.runId())
                || !original.work().equals(request.permit().work())) {
            throw new IllegalArgumentException("Publication does not match the retained build");
        }
        Credentials.Scm scm = credentials.scm(request.runId(), request.scmCredential());
        Map<String, String> env = new HashMap<>(PublisherEnvironments.publisherEnvironment(original.execution(), scm));
        // Preserve the original floor too: a policy edit cannot weaken a run's initial path bounds.
        Set<String> paths = new LinkedHashSet<>(original.execution().protectedPaths());
        paths.addAll(request.permit().protectedPaths());
        env.put("SPIRE_PROTECTED_PATHS", String.join(",", paths));
        env.put("SPIRE_PERMITTED_HEAD", request.permit().head());
        env.put("SPIRE_PERMIT_ISSUED_AT", request.permit().issuedAt().toString());
        env.putAll(PublisherEnvironments.existingBranchEnvironment(original, request.permit()));
        env.put("SPIRE_PERMIT_EXPIRES_AT", request.permit().expiresAt().toString());
        return env;
    }
}
