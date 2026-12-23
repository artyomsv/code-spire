package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.harness.HarnessAdapter;
import dev.codespire.harness.HarnessInvocation;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.RunRuntime;
import dev.codespire.runtime.RunUnitSpec;
import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import jakarta.inject.Inject;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Turns a command into the three-container run unit of ADR-039.
 *
 * <p><b>The security properties of the whole design are decided here, by what each container is
 * handed.</b> Nothing downstream can restore a property this method gives away:
 *
 * <ul>
 *   <li>the agent gets the workspace and NO write credential — so it physically cannot push, gate or no gate.
 *       It never gets an API key: the model proxy beside it holds the credential, and a unit with none is refused
 *       ({@link #PROXY_REQUIRED}). Only a subscription seat may sit in an agent;</li>
 *   <li>the publisher gets the write credential and the gate's rules, and NOT the workspace — so it
 *       can never reach agent-authored git config or hooks;</li>
 *   <li>{@code /handoff} is writable by the agent and read-only to the publisher;</li>
 *   <li>the init container gets the clone credential — read-only in the design, and today the
 *       machine account's single secret, which can also write. The agent is on the far side of
 *       that either way: it receives no git credential at all. See {@code docs/UNVERIFIED.md} §E.</li>
 * </ul>
 *
 * <p>Each is asserted by a test, because each is a boundary rather than a preference. Two of them
 * are additionally enforced by {@link RunUnitSpec}'s own constructor, which refuses a publisher that
 * can write to anything the agent can write to — a second line of defence added after review found
 * that the typed read-only flag was being set correctly and read by nobody.
 */
@ApplicationScoped
public class RunUnitBuilder {

    static final String WORKSPACE = "workspace";

    static final String HANDOFF = "handoff";

    /**
     * Not a constant: a registry prefix and a digest are the deployment's to choose, and a
     * {@code latest} tag cannot say which publisher gated a run. The agent image is configured the
     * same way on the orchestrator (FactoryConfig); these are the two halves of one run unit.
     */
    @ConfigProperty(name = "spire.run.publisher-image")
    String publisherImage;

    /**
     * The longest wall clock a command may carry. RunAckBudget sizes the channel's ack threshold
     * to this number; a command asking for more would outlive the budget the guard promised, so it
     * is refused as BAD_COMMAND before a container exists rather than honoured.
     */
    @ConfigProperty(name = "spire.run.max-wall-clock-seconds")
    long maxWallClockSeconds;

    /** How deep a review's init first clones (ShallowReviewClone); 0 clones everything, as a build always does. */
    @ConfigProperty(name = "spire.run.review-clone-depth")
    int reviewCloneDepth = 100;

    /**
     * Whether a unit's agent reaches the network only through its egress proxy, and whether that proxy refuses. The
     * hosts come from the harness, and from an administrator's setting ({@link AgentInternetAccess}).
     */
    @ConfigProperty(name = "spire.run.egress.mode")
    EgressPolicy.Mode egressMode;

    /**
     * Which units hold their model credential in a model proxy (harness reviews step 3). OFF in a builder made by hand;
     * the deployment's default is ALL.
     */
    @ConfigProperty(name = "spire.run.credential-proxy.mode")
    CredentialProxyMode credentialProxyMode = CredentialProxyMode.OFF;

    /** Checked at startup by {@link ModelProxyImageCheck}; a proxied run fails as IMAGE_UNAVAILABLE without it. */
    @ConfigProperty(name = "spire.run.credential-proxy.image")
    String modelProxyImage;

    /** An agent can write an object bomb; the publisher refuses one larger than this. */
    static final long BUNDLE_MAX_BYTES = 256L * 1024 * 1024;

    /** The chart's files/unit-sizes.yaml repeats this, {@link #NANO_CPUS} and {@link #DISK_BYTES} (ChartAgentLimitsTest). */
    static final long MEMORY_BYTES = 4L * 1024 * 1024 * 1024;

    /**
     * The disk budget a run unit declares. <b>How much of it an arm can actually spend differs.</b>
     *
     * <p>On <b>Kubernetes</b> it bounds each volume of the unit, an {@code emptyDir} that outlives init. Only
     * {@code /tmp} is in memory; the others are on node disk, where passing the limit evicts the pod.
     *
     * <p>On <b>Docker</b> it buys the AGENT's {@code /tmp} and nothing else. The shared volumes are
     * not bounded there — a tmpfs local volume is dropped when the last container using it stops, so
     * a tmpfs {@code /workspace} would wipe the clone between init exiting and the agent starting —
     * and the init and publisher containers are deliberately left alone, because the publisher clones
     * into {@code java.io.tmpdir} and a bound {@code /tmp} there fails a large repository AFTER the
     * model has been paid. See {@code DockerRunRuntime.tmpFsFor}; the residual is
     * {@code techdebt/spire-runtime-docker/2-3-…} and RUN-TOPOLOGY §9.7.
     *
     * <p>So on Docker a large clone goes to the UNBOUNDED {@code /workspace} and can fill the daemon's disk.
     *
     * <p>Sized against {@link #MEMORY_BYTES} because a tmpfs is charged to the container's memory
     * cgroup: 2 GiB of scratch inside a 4 GiB container leaves the agent process the other half. Note
     * the limit is PER CONTAINER, so a unit's worst case is not 4 GiB but three times it.
     */
    static final long DISK_BYTES = 2L * 1024 * 1024 * 1024;

    static final long NANO_CPUS = 2_000_000_000L;

    @Inject
    Credentials credentials;

    /** The arm that will place the unit, asked only what it gives an agent; nothing is created here. */
    @Inject
    RunRuntime runtime;

    /**
     * The deployment's corporate CA bundle and proxy, applied to all three containers.
     *
     * <p>Read here rather than folded into each ContainerSpec below, so that "every container
     * of the unit" is a property of {@link RunUnitSpec} and not of this method. The init
     * container is the one most easily forgotten and the most damaging to forget: without the
     * bundle its clone fails at the forge, and a clone failure reads like a bad credential.
     */
    @Inject
    EnterpriseEnvironmentConfig enterprise;

    /**
     * The unit {@code wrapper} names (null for an ordinary run), with its harness's model call paths: what the launcher
     * runs. Each kind is its own method so a test can fake one.
     */
    BuiltUnit built(RunCommand.ExecuteRun command, RunCommand wrapper, HarnessAdapter adapter) {
        if (wrapper instanceof RunCommand.ExecuteWorkRun held) return builtHeld(held, adapter);
        if (wrapper instanceof RunCommand.ExecuteWorkDraftRun draft) return builtReadOnly(draft, adapter);
        if (wrapper instanceof RunCommand.ExecuteReviewRun review) return builtReview(review, adapter);
        if (wrapper instanceof RunCommand.ExecuteUntrustedReviewRun fork) return builtUntrustedReview(fork, adapter);
        return builtRun(command, adapter);
    }

    BuiltUnit builtRun(RunCommand.ExecuteRun command, HarnessAdapter adapter) {
        return build(command, adapter, UnitTopology.CONTINUOUS).shaped(unit -> ForgeFetchHost.added(unit, command.remoteUri()));
    }

    /**
     * A specification or plan run's unit (M4 slice 3): init and agent as {@link #builtRun}, and a publisher that runs
     * {@code spire-publish-none} with the handoff and no write credential, so it cannot push even if its code were wrong.
     */
    BuiltUnit builtReadOnly(RunCommand.ExecuteWorkDraftRun draft, HarnessAdapter adapter) {
        return build(draft.execution(), adapter, UnitTopology.READ_ONLY)
                .shaped(unit -> ForgeFetchHost.added(unit.withPublisher(
                        PublisherEnvironments.readOnly(unit.publisher())), draft.execution().remoteUri()));
    }

    BuiltUnit builtReview(RunCommand.ExecuteReviewRun review, HarnessAdapter adapter) {
        return build(review.execution(), adapter, UnitTopology.REVIEW)
                .shaped(unit -> ReviewUnits.shaped(unit, review, reviewCloneDepth));
    }

    /**
     * A fork pull request's review unit (harness reviews, step 8), refused unless its model proxy holds the credential
     * ({@link UntrustedReviewUnits}). Init is given the pull ref to fetch the head from.
     */
    BuiltUnit builtUntrustedReview(RunCommand.ExecuteUntrustedReviewRun review, HarnessAdapter adapter) {
        // Decided before the unit is built: an API key and Claude Code each refuse an unproxied run in words of their
        // own, and a fork's refusal must say what it is whatever the harness and the payment.
        // The build below decrypts and asks for the route again: a fork is rare, and one build path serves every review.
        if (proxiedCredential(review.execution(), adapter, UnitTopology.REVIEW).isEmpty()) {
            throw new IllegalStateException(FORK_PROXY_REQUIRED);
        }
        return builtReview(review.asReview(), adapter)
                .shaped(unit -> UntrustedReviewUnits.sealed(unit, review.pullRef()));
    }

    /** The variable a trusted init reads the branch to keep under refs/spire-base from (spire-publisher's CloneMain). */
    static final String FETCH_BRANCH = "SPIRE_FETCH_BRANCH";

    static final String MERGED_BASE_TIP = "SPIRE_MERGED_BASE_TIP";

    /** The variable init reads a fork's pull ref from, to fetch the head onto the review branch (CloneMain). */
    static final String FETCH_REF = "SPIRE_FETCH_REF";

    static final String CLONE_DEPTH = "SPIRE_CLONE_DEPTH"; // a review's first clone depth (CloneMain); unset: all

    /** The detail of a fork review refused because no model proxy would hold its credential. */
    static final String FORK_PROXY_REQUIRED = "fork_requires_credential_proxy";

    /** The detail of any other run refused because its agent would hold an API key ({@link AgentCredential#direct}). */
    static final String PROXY_REQUIRED = "credential_proxy_required";

    /** The same container with one more environment variable. */
    static ContainerSpec withVariable(ContainerSpec container, String name, String value) {
        Map<String, String> env = new LinkedHashMap<>(container.environment());
        env.put(name, value);
        return new ContainerSpec(container.image(), container.argv(), env, container.mounts(), container.entrypoint());
    }

    /** Where a retried build's init reads the previous run's handoff. */
    static final String CHECKPOINT_PATH = "/checkpoint";

    BuiltUnit builtHeld(RunCommand.ExecuteWorkRun command, HarnessAdapter adapter) {
        return build(command.execution(), adapter, UnitTopology.HELD)
                .shaped(unit -> ForgeFetchHost.added(heldUnit(unit, command), command.execution().remoteUri()));
    }

    private static RunUnitSpec heldUnit(RunUnitSpec unit, RunCommand.ExecuteWorkRun command) {
        ContainerSpec publisher = PublisherEnvironments.held(unit.publisher(), command);
        if (!command.execution().pushesToAnExistingBranch()) return unit.withPublisher(publisher);
        // A land fix (M4 slice 7a) builds on the item's own branch and may merge the pull request's base.
        // The trusted init keeps that base under refs/spire-base, because removing origin drops every
        // remote-tracking ref. The agent still receives no remote and no credential.
        ContainerSpec init = withVariable(unit.init(), FETCH_BRANCH, command.execution().protectedBranch());
        // Init merges the very commit the gate excuses, before the agent starts (artyomsv/code-spire#694).
        if (command.mergedBaseTip() != null) init = withVariable(init, MERGED_BASE_TIP, command.mergedBaseTip());
        return unit.withInit(init).withPublisher(publisher);
    }

    private BuiltUnit build(RunCommand.ExecuteRun command, HarnessAdapter adapter, UnitTopology topology) {
        if (command.maxWallClockSeconds() > maxWallClockSeconds) {
            throw new IllegalArgumentException("the command asks for a wall clock of " + command.maxWallClockSeconds()
                    + "s, over this worker's spire.run.max-wall-clock-seconds (" + maxWallClockSeconds
                    + "); the channel's ack budget is sized to the latter");
        }
        Credentials.Scm scm = credentials.scm(command.runId(), command.scmCredential());
        AgentCredential credential = agentCredential(command, adapter, topology);
        HarnessInvocation invocation = credential.invocation();

        ContainerSpec publisher = new ContainerSpec(
                publisherImage,
                List.of(topology.publisherCommand()),
                PublisherEnvironments.publisherEnvironment(command, scm),
                // Read-only, and the ONLY volume it sees. Not the workspace.
                List.of(Mount.readOnly(HANDOFF, "/handoff")));

        EgressPolicy deployment = egressMode == EgressPolicy.Mode.OFF ? EgressPolicy.OFF
                : new EgressPolicy(egressMode, adapter.egressHosts(invocation));
        AgentInternetAccess internet = AgentInternetAccess.of(command, topology);
        RunUnitSpec unit = new RunUnitSpec(command.runId(), RunUnitContainers.init(command, scm, publisherImage),
                RunUnitContainers.agent(command, adapter, invocation), publisher, enterprise.environment(),
                internet.egress(deployment, credential),
                MEMORY_BYTES, NANO_CPUS, DISK_BYTES, Duration.ofSeconds(command.maxWallClockSeconds()));
        RunUnitSpec proxied = credential.attachModelProxy(unit, modelProxyImage);
        return new BuiltUnit(keepsInstalledInternet(topology) ? internet.attachWebKeepingInstalled(proxied)
                : internet.attachWeb(proxied), credential.modelCallPaths(), internet.sharedWith(deployment, credential));
    }

    /**
     * Whether a model proxy must not cost this unit's agent the internet it had without one: the arm says whether its
     * builds had any, and a read-only run needs none.
     */
    private boolean keepsInstalledInternet(UnitTopology topology) {
        return topology.writesCode() && runtime.keepsInstalledInternet();
    }

    /** Where the run's model credential goes: a model proxy when one can hold it, else the agent, which takes a seat only. */
    private AgentCredential agentCredential(RunCommand.ExecuteRun command, HarnessAdapter adapter, UnitTopology topology) {
        return proxiedCredential(command, adapter, topology)
                .orElseGet(() -> AgentCredential.direct(invocation(command, topology, harnessEnv(command))));
    }

    /**
     * The credential in a model proxy, or empty when none can hold it: the mode, egress off, or an arm with no route.
     * The adapter is asked with placeholders only, so it cannot leak what it was never handed.
     */
    Optional<AgentCredential> proxiedCredential(RunCommand.ExecuteRun command, HarnessAdapter adapter,
                                                UnitTopology topology) {
        if (!proxies(topology)) {
            return Optional.empty();
        }
        Map<String, String> real = harnessEnv(command);
        HarnessInvocation placeholders = invocation(command, topology, ModelProxyEnvironment.placeholders(real)).proxied();
        return adapter.credentialRoute(placeholders).map(route -> AgentCredential.proxied(placeholders, route, real));
    }

    private Map<String, String> harnessEnv(RunCommand.ExecuteRun command) {
        return credentials.harnessEnv(command.runId(), command.harnessCredential(), command.harnessSignIn());
    }

    /** Whether the mode names this unit's kind and the egress proxy, the model proxy's only way out, is on. */
    private boolean proxies(UnitTopology topology) {
        boolean byMode = topology == UnitTopology.REVIEW ? credentialProxyMode.proxiesReviewUnits()
                : credentialProxyMode.proxiesBuildUnits();
        return byMode && egressMode != EgressPolicy.Mode.OFF;
    }

    /** The invocation with its credential in the agent; {@link HarnessInvocation#proxied} moves it to the proxy. */
    private static HarnessInvocation invocation(RunCommand.ExecuteRun command, UnitTopology topology,
                                                Map<String, String> credentials) {
        return new HarnessInvocation(command.runId(), topology.prompt(command.prompt()), "/workspace", command.model(),
                credentials, Duration.ofSeconds(command.maxWallClockSeconds()), command.reasoningEffort())
                .withProjectGuidance(topology.guidance());
    }
}
