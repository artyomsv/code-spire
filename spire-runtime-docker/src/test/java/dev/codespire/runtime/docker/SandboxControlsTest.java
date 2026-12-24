package dev.codespire.runtime.docker;

import com.github.dockerjava.api.model.Capability;
import com.github.dockerjava.api.model.HostConfig;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.RunUnitSpec;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-039 makes the container the security boundary. These assert that the controls implementing it
 * reach every container of a run unit.
 *
 * <p><b>Written because a repo-wide grep found NOTHING asserting any of them.</b> Not
 * {@code withCapDrop}, not {@code no-new-privileges}, not {@code withPidsLimit}, not
 * {@code withMemory}, in any test in any module. The daemon-driving integration test asserts
 * BEHAVIOURS — a file is readable, an exit code survives, a drain window elapses — and never
 * inspects a {@code HostConfig}, so it is blind to these by construction. A silent removal of any of
 * them would have left every suite green.
 *
 * <p>JVM-level, no daemon: building a {@code HostConfig} opens no socket, which is what makes this
 * cheap enough to run on every commit rather than in the ten-minute tier where the rest of this
 * arm's coverage lives.
 */
class SandboxControlsTest {

    /** What the builder sets today; the point is that removing any of them fails here. */
    private static final long PIDS_LIMIT = 512;

    /** The agent builds the repository: Gradle and its test JVMs need more threads than 512. */
    private static final long AGENT_PIDS_LIMIT = 4096;

    private static final long MEMORY_BYTES = 4L * 1024 * 1024 * 1024;

    private static final long NANO_CPUS = 2_000_000_000L;

    static final long DISK_BYTES = 64L * 1024 * 1024;

    private final DockerRunRuntime runtime = new DockerRunRuntime();

    private static ContainerSpec container(List<Mount> mounts) {
        return new ContainerSpec("acme/agent:1", List.of("run"), Map.of(), mounts);
    }

    private static RunUnitSpec unit() {
        return new RunUnitSpec("run::github:acme/app:finding-1:1",
                container(List.of(Mount.writable("workspace", "/workspace"))),
                container(List.of(Mount.writable("workspace", "/workspace"),
                        Mount.writable("handoff", "/handoff"))),
                container(List.of(Mount.readOnly("handoff", "/handoff"))),
                EnterpriseEnvironment.NONE, EgressPolicy.OFF, MEMORY_BYTES, NANO_CPUS, DISK_BYTES, Duration.ofMinutes(30));
    }

    /**
     * All three containers, not just the agent.
     *
     * <p>The agent is the one running untrusted model output, but the publisher holds the git write
     * credential and the init container holds the clone credential — a privilege escalation in
     * either is worth as much to an attacker. "Two of three" is the shape a per-container
     * implementation produces, and it is what this loop exists to refuse.
     */
    @Test
    void everyContainerOfAUnitDropsCapabilitiesAndCannotGainPrivileges() {
        RunUnitSpec spec = unit();

        for (ContainerSpec container : List.of(spec.init(), spec.agent(), spec.publisher())) {
            HostConfig host = runtime.hostConfigFor(spec, container);

            assertEquals(List.of(Capability.ALL), Arrays.asList(host.getCapDrop()),
                    "default capabilities include CAP_NET_RAW and CAP_SETUID; this container runs "
                            + "untrusted model output at full shell access");
            assertTrue(host.getSecurityOpts().contains("no-new-privileges"),
                    "without it a setuid binary in the image escalates inside the container");
        }
    }

    /**
     * A fork bomb in an unconfined container exhausts the HOST's pid_max, not just its own.
     *
     * <p>Memory and CPU alone do not bound it — that is the whole reason the pids limit is there.
     */
    @Test
    void everyContainerIsBoundedInProcessesMemoryAndCpu() {
        RunUnitSpec spec = unit();

        for (ContainerSpec container : List.of(spec.init(), spec.agent(), spec.publisher())) {
            HostConfig host = runtime.hostConfigFor(spec, container);

            assertEquals(container == spec.agent() ? AGENT_PIDS_LIMIT : PIDS_LIMIT, host.getPidsLimit());
            assertEquals(MEMORY_BYTES, host.getMemory());
            assertEquals(NANO_CPUS, host.getNanoCPUs());
        }
    }

    /** What a host can bear is the operator's to say. The containers that build nothing do not follow. */
    @Test
    void theDeploymentsTaskLimitReachesTheAgentOnly() {
        DockerRunRuntime limited = new DockerRunRuntime(null, "TEST-egress:1", 1000);
        RunUnitSpec spec = unit();

        assertEquals(1000L, limited.hostConfigFor(spec, spec.agent()).getPidsLimit());
        assertEquals(PIDS_LIMIT, limited.hostConfigFor(spec, spec.publisher()).getPidsLimit());
    }

    /**
     * Auto-remove stays OFF, because salvage reads an exit code and a removed container has none.
     *
     * <p>Asserted rather than assumed: it is the one setting here whose absence looks like tidiness
     * and costs the run's outcome.
     */
    @Test
    void aContainerIsNotAutoRemovedBecauseSalvageMustReadItsExitCode() {
        HostConfig host = runtime.hostConfigFor(unit(), unit().agent());

        assertEquals(Boolean.FALSE, host.getAutoRemove());
    }

    /**
     * The publisher's handoff mount is read-only, and the agent's is not.
     *
     * <p>This is ADR-039's central invariant, and its only other guard is one method of a
     * ten-minute daemon suite — measured: flipping both binds to read-write leaves the JVM tier
     * green in seven seconds. Cheap enough to assert here as well.
     */
    @Test
    void thePublisherCannotWriteWhatTheAgentCanWrite() {
        RunUnitSpec spec = unit();

        assertTrue(runtime.hostConfigFor(spec, spec.publisher()).getBinds()[0].getAccessMode()
                        .toString().equals("ro"),
                "the publisher holds the push credential; that is safe only while the agent cannot "
                        + "reach anything it writes");
        assertTrue(Arrays.stream(runtime.hostConfigFor(spec, spec.agent()).getBinds())
                        .anyMatch(bind -> bind.getAccessMode().toString().equals("rw")),
                "and the agent must still be able to write its own workspace");
    }

    /**
     * The AGENT's {@code /tmp} is bounded.
     *
     * <p>Memory, CPU and process count were bounded and disk was not, so one
     * {@code fallocate -l 500G} from an agent at full shell access filled the daemon's disk and
     * took every concurrent run with it — and on a developer machine the databases beside it.
     *
     * <p>{@code /tmp} specifically because it is the one writable path every image has whatever it
     * mounts. Bounding only the unit volumes would leave an agent free to write here instead.
     */
    @Test
    void theAgentGetsASizeBoundedTmp() {
        RunUnitSpec spec = unit();

        Map<String, String> tmpFs = runtime.hostConfigFor(spec, spec.agent()).getTmpFs();
        assertNotNull(tmpFs, "the agent has no tmpfs, so its /tmp is the daemon's disk");
        assertEquals("rw,nosuid,nodev,size=" + DISK_BYTES, tmpFs.get("/tmp"),
                "asserted whole, not by substring: size=671088640 contains size=67108864, so a "
                        + "ten-fold budget error would satisfy a contains() check");
    }

    /**
     * The init and publisher containers are deliberately NOT bounded, and this pins the reason.
     *
     * <p><b>Bounding all three was the first version, and it was a regression.</b> The publisher
     * clones the repository into {@code java.io.tmpdir}, so a bound {@code /tmp} turns any
     * repository larger than the budget into an {@code ENOSPC} at publish time — after the agent
     * has been paid, with nothing delivered — where before it simply worked.
     *
     * <p>The threat model settles it: this is a containment control against untrusted model output
     * at full shell access. Init and publisher run this project's own code and hold the credentials
     * the agent is denied. Bounding them buys no containment and costs a working publish.
     */
    @Test
    void theInitAndPublisherContainersAreNotTmpfsBounded() {
        RunUnitSpec spec = unit();

        for (ContainerSpec container : List.of(spec.init(), spec.publisher())) {
            Map<String, String> tmpFs = runtime.hostConfigFor(spec, container).getTmpFs();
            assertTrue(tmpFs == null || !tmpFs.containsKey("/tmp"),
                    "this container runs our own code and clones into java.io.tmpdir; bounding it "
                            + "fails a large repository AFTER the model has been paid: " + tmpFs);
        }
    }

    /**
     * The bound is the SPEC's number, not a constant of this arm's own.
     *
     * <p>Two values for one decision is how a limit gets raised in one place and enforced from the
     * other — the shape the drain window was caught by, where a guard that did not read the arm's
     * value kept passing after the arm changed it.
     */
    @Test
    void theTmpBoundComesFromTheSpecRatherThanAConstant() {
        long unusualBudget = 123L * 1024 * 1024;
        RunUnitSpec spec = new RunUnitSpec("run_disk",
                container(List.of(Mount.writable("ws", "/workspace"))),
                container(List.of(Mount.writable("ws", "/workspace"))),
                container(List.of(Mount.readOnly("ho", "/handoff"))),
                EnterpriseEnvironment.NONE, EgressPolicy.OFF, MEMORY_BYTES, NANO_CPUS, unusualBudget,
                Duration.ofMinutes(30));

        HostConfig config = runtime.hostConfigFor(spec, spec.agent());

        assertEquals("rw,nosuid,nodev,size=" + unusualBudget, config.getTmpFs().get("/tmp"),
                "the arm must spend the budget the spec declared: " + config.getTmpFs());
    }

    /**
     * A unit with no disk bound is refused before any container exists.
     *
     * <p>The same rule memory and CPU already had — "unlimited is not a limit" — extended to the
     * third resource. A spec that reached an arm with an unbounded disk would be enforced by
     * nothing, and every arm would have to remember to check.
     */
    @Test
    void aUnitWithNoDiskBoundIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> new RunUnitSpec("run_unbounded",
                container(List.of()), container(List.of()), container(List.of()),
                EnterpriseEnvironment.NONE, EgressPolicy.OFF, MEMORY_BYTES, NANO_CPUS, 0, Duration.ofMinutes(30)));
    }

    /**
     * Behind the proxy, the agent alone is placed on the unit's internal network; init and the publisher keep the
     * daemon's default, which reaches the forge. With egress off, nobody's network changes.
     */
    @Test
    void onlyAProxiedAgentIsPlacedOnTheUnitsInternalNetwork() {
        RunUnitSpec off = unit();
        RunUnitSpec proxied = new RunUnitSpec(off.runId(), off.init(), off.agent(), off.publisher(), off.enterprise(),
                new EgressPolicy(EgressPolicy.Mode.REPORT, java.util.Set.of()),
                off.memoryBytes(), off.nanoCpus(), off.diskBytes(), off.wallClock());

        assertEquals(DockerRunNetworks.agentNetworkName(off.runId()),
                runtime.hostConfigFor(proxied, proxied.agent()).getNetworkMode());
        for (ContainerSpec trusted : List.of(proxied.init(), proxied.publisher())) {
            assertEquals(null, runtime.hostConfigFor(proxied, trusted).getNetworkMode());
        }
        assertEquals(null, runtime.hostConfigFor(off, off.agent()).getNetworkMode());
    }
}
