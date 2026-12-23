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
import java.util.Set;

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
    EnterpriseEnvironmentConfig enterprise;

    /**
     * The verify unit for one attempt against a held build (M4, spec §3.1): a prepare container in the publisher
     * image with the build's own read credential, and one container per check in the build's agent image with
     * no credential and only the new verify volume mounted. What the checks may reach is the repository's internet
     * setting, as the build's plan gate approved it.
     */
    public VerifyUnitSpec verifyUnit(RunCommand.ExecuteWorkRun held, RunCommand.VerifyWork command) {
        if (!held.runId().equals(command.runId()) || !held.work().equals(command.work())) {
            throw new IllegalArgumentException("A verify must name the held build it checks");
        }
        if (command.timeoutSeconds() > maxWallClockSeconds) {
            throw new IllegalArgumentException("the verify time limit of " + command.timeoutSeconds()
                    + "s is over this worker's spire.run.max-wall-clock-seconds (" + maxWallClockSeconds + ")");
        }
        RunCommand.ExecuteRun execution = held.execution();
        String volume = VerifyUnitSpec.VOLUME_PREFIX + command.attemptId();
        ContainerSpec prepare = new ContainerSpec(publisherImage, List.of("spire-verify-prepare"),
                prepareEnvironment(execution, command),
                List.of(Mount.readOnly(RunUnitBuilder.HANDOFF, "/handoff"),
                        Mount.writable(volume, VerifyUnitSpec.WORKSPACE_PATH)));
        List<ContainerSpec> checks = command.commands().stream()
                .map(line -> new ContainerSpec(execution.agentImage(), List.of(line), Map.of(),
                        List.of(Mount.writable(volume, VerifyUnitSpec.WORKSPACE_PATH)), List.of("/bin/sh", "-c")))
                .toList();
        // From the build's own approved setting, never from its unit: a unit carries no web proxy for "off", and none
        // when its agent has no model proxy.
        CheckInternet internet = new AgentInternetAccess(execution.agentInternet())
                .forChecks(command.runId(), egressMode);
        return new VerifyUnitSpec(command.runId(), command.attemptId(), prepare, checks, enterprise.environment(),
                RunUnitBuilder.MEMORY_BYTES, RunUnitBuilder.NANO_CPUS, RunUnitBuilder.DISK_BYTES,
                Duration.ofSeconds(command.timeoutSeconds())).withInternet(internet);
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
        ContainerSpec publisher = new ContainerSpec(held.publisher().image(), List.of("spire-publish-permitted"),
                env, held.publisher().mounts());
        return held.withPublisher(publisher);
    }
}
