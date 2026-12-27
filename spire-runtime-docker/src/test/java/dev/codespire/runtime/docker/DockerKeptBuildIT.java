package dev.codespire.runtime.docker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.dockerjava.api.command.InspectVolumeResponse;
import com.github.dockerjava.api.model.Container;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What the watchdog's stop of a kept build does on a real daemon. It repeats at every sweep, for days. */
class DockerKeptBuildIT {

    private static final String RUN = "TEST-kept-build";

    private static final PublicationKey KEY = new PublicationKey("a".repeat(64));

    private static final long MEMORY_BYTES = 64L * 1024 * 1024;

    private static final long NANO_CPUS = 500_000_000L;

    private static final long DISK_BYTES = 16L * 1024 * 1024;

    private static final Duration WALL_CLOCK = Duration.ofSeconds(60);

    private final DockerRunRuntime runtime = new DockerRunRuntime();

    private final KillLog log = new KillLog();

    @BeforeEach
    void start() {
        clear();
        log.open();
    }

    @AfterEach
    void stop() {
        log.close();
        clear();
    }

    @Test
    void aCancelOfAnEndedBuildWarnsOfNothing() {
        RunHandle handle = runtime.createHeld(unit("echo TEST-retained > /handoff/result", "true"), KEY);
        assertEquals(0, runtime.salvage(handle).exitCode());

        assertFalse(runtime.hasLiveProcess(handle));
        runtime.cancel(handle);

        assertEquals(List.of(), log.said());
        assertTrue(runtime.publicationHeld(handle));
    }

    @Test
    void aBuildThatStillRunsIsLiveUntilACancel() {
        RunHandle handle = runtime.createHeld(unit("sleep 60", "sleep 60"), KEY);
        assertTrue(runtime.hasLiveProcess(handle));

        runtime.cancel(handle);

        assertFalse(runtime.hasLiveProcess(handle));
    }

    private static RunUnitSpec unit(String agent, String publisher) {
        List<Mount> writable = List.of(Mount.writable("ws", "/workspace"), Mount.writable("ho", "/handoff"));
        return new RunUnitSpec(RUN, shell("echo TEST-seed > /workspace/seed", writable), shell(agent, writable),
                shell(publisher, List.of(Mount.readOnly("ho", "/handoff"))), EnterpriseEnvironment.NONE,
                EgressPolicy.OFF, MEMORY_BYTES, NANO_CPUS, DISK_BYTES, WALL_CLOCK);
    }

    private static ContainerSpec shell(String script, List<Mount> mounts) {
        return new ContainerSpec(DockerUnits.IMAGE, List.of("sh", "-c", script), Map.of(), mounts);
    }

    /** By this test's exact label, independent of the production guards. */
    private void clear() {
        List<Container> containers = runtime.client().listContainersCmd().withShowAll(true)
                .withLabelFilter(Map.of(DockerRunRuntime.RUN_ID_LABEL, RUN)).exec();
        for (Container container : containers) {
            runtime.client().removeContainerCmd(container.getId()).withForce(true).exec();
        }
        List<InspectVolumeResponse> volumes = runtime.client().listVolumesCmd()
                .withFilter("label", List.of(DockerRunRuntime.RUN_ID_LABEL + "=" + RUN)).exec().getVolumes();
        for (InspectVolumeResponse volume : volumes) {
            runtime.client().removeVolumeCmd(volume.getName()).exec();
        }
    }
}
