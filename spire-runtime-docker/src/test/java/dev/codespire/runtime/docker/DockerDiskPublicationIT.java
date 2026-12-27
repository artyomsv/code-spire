package dev.codespire.runtime.docker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.HeldPublish;
import dev.codespire.runtime.HeldStart;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** What the publisher of a build on its disk is asked before it is made and started. */
class DockerDiskPublicationIT {
    private final StoredUnits units = new StoredUnits();
    private final UUID permit = UUID.randomUUID();
    private final List<String> lines = new ArrayList<>();
    private RunHandle run;

    @AfterEach
    void clear() {
        units.clearAll();
    }

    private Finalization publish(HeldStart start) {
        ContainerSpec unused = StoredUnits.part("true", List.of());
        ContainerSpec publisher = new ContainerSpec(StoredUnits.ALPINE, List.of("sh", "-c", "cat /handoff/result"), Map.of(),
                List.of(Mount.readOnly("handoff", "/handoff")));
        RunUnitSpec publication = new RunUnitSpec(run.runId(), unused, unused, publisher, EnterpriseEnvironment.NONE,
                EgressPolicy.OFF, 64L << 20, 500_000_000L, 16L << 20, Duration.ofSeconds(30));
        return units.runtime.publishHeld(run, new HeldPublish(StoredUnits.KEY, permit, publication, lines::add, start));
    }

    private String status() {
        return units.byRole(run.runId(), DockerRunRuntime.DELIVERY).orElseThrow().getState().getStatus();
    }

    /** With Disk selected too. From the mark on it may have pushed, so nothing may run before it. */
    @Test
    void aBuildOnTheDiskIsPublishedFromItAfterItsMark() {
        run = units.finished("disk-mark");
        List<String> seen = new ArrayList<>();

        Finalization end = publish(new HeldStart(() -> true, () -> seen.add(status())));

        assertTrue(end.salvaged(), end.detail());
        assertEquals(List.of("created"), seen);
        assertEquals(List.of("TEST-bundle"), lines);
    }

    @Test
    void aPublicationWithAnotherOwnerStartsNothing() {
        run = units.finished("disk-owner");

        Finalization end = publish(new HeldStart(() -> true, () -> false));

        assertFalse(end.salvaged());
        assertEquals("created", status());
        assertEquals(List.of(), lines);
    }

    /** Nothing is said about the publication then: a line would be read as the end of a publisher that never was. */
    @Test
    void aPublisherThatMayHavePushedAndIsGoneIsNotMadeAgain() {
        run = units.finished("disk-gone");

        Finalization end = publish(new HeldStart(() -> true, () -> true, () -> false));

        assertFalse(end.salvaged());
        assertTrue(units.runtime.publisherGone(run, permit));
        assertEquals(List.of(), lines);
    }

    /** Another worker reads what this permit's publisher did. It may have pushed, so no mark is asked for. */
    @Test
    void aPublisherOfAnEarlierCallIsToldAndNotMarkedAgain() {
        run = units.finished("disk-found");
        publish(new HeldStart(() -> true, () -> true));
        List<String> asked = new ArrayList<>();

        publish(new HeldStart(() -> true, () -> asked.add("marked"), () -> true, () -> asked.add("found")));

        assertEquals(List.of("found"), asked);
    }

    /** A worker died between the mark and the start. */
    @Test
    void aPublisherThatWasOnlyMadeIsStartedAlsoWhenNoOtherOneMayBeMade() {
        run = units.finished("disk-made");
        publish(new HeldStart(() -> true, () -> false));

        Finalization end = publish(new HeldStart(() -> true, () -> true, () -> false));

        assertTrue(end.salvaged(), end.detail());
        assertEquals(List.of("TEST-bundle"), lines);
    }
}
