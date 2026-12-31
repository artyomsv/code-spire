package dev.codespire.runtime.docker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.dockerjava.api.command.InspectContainerResponse;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.HeldPublish;
import dev.codespire.runtime.HeldStart;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.StoreLink;
import dev.codespire.runtime.VerifyRun;
import dev.codespire.runtime.VerifyUnitSpec;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** A publisher and a check of a build that has nothing left on this daemon. The link is never called. */
class DockerStoredPublicationIT {
    private static final Map<String, String> LINK = Map.of(StoreLink.VARIABLE, "https://store.example.test/TEST-get-link");
    private static final HeldStart MAY_START = new HeldStart(() -> true, () -> true);

    private final StoredUnits units = new StoredUnits();
    private final UUID permit = UUID.randomUUID();
    private final List<String> lines = new ArrayList<>();
    private RunHandle run;

    @org.junit.jupiter.api.BeforeEach
    void localPublisherImage() {
        units.runtime.ensureImage(StoredUnits.ALPINE);
    }

    @AfterEach
    void clear() {
        units.clearAll();
    }

    private void nothingIsHere(String suffix) {
        String id = units.named(suffix);
        run = new RunHandle(id, id);
    }

    private RunUnitSpec publication(ContainerSpec publisher) {
        ContainerSpec unused = StoredUnits.part("true", List.of());
        return new RunUnitSpec(run.runId(), unused, unused, publisher, EnterpriseEnvironment.NONE, EgressPolicy.OFF,
                64L << 20, 500_000_000L, 16L << 20, Duration.ofSeconds(30));
    }

    private static ContainerSpec reading(String script) {
        return new ContainerSpec(StoredUnits.ALPINE, List.of("sh", "-c", script), LINK, List.of());
    }

    private Finalization publish(ContainerSpec publisher, HeldStart start) {
        return units.runtime.publishHeld(run,
                new HeldPublish(StoredUnits.KEY, permit, publication(publisher), lines::add, start));
    }

    private InspectContainerResponse publisher() {
        return units.byRole(run.runId(), DockerRunRuntime.DELIVERY).orElseThrow();
    }

    @Test
    void onePermitHasOnePublisher() {
        nothingIsHere("publish");
        for (int i = 0; i < 2; i++) {
            lines.clear();

            Finalization end = publish(reading("echo TEST-pushed"), MAY_START);

            assertTrue(end.salvaged(), end.detail());
            assertEquals(List.of("TEST-pushed"), lines);
            assertEquals(1, units.containers(run.runId()).size());
        }
        assertTrue(units.runtime.publicationHeld(run));
    }

    /** From the mark on it may have pushed, so nothing may run before it, and a create that fails must leave none. */
    @Test
    void theMarkIsAskedForBetweenTheCreateAndTheStart() {
        nothingIsHere("mark");
        List<String> seen = new ArrayList<>();

        publish(reading("true"), new HeldStart(() -> true, () -> seen.add(publisher().getState().getStatus())));

        assertEquals(List.of("created"), seen);
    }

    @Test
    void aPublisherThatCannotBeMadeLeavesNoMark() {
        nothingIsHere("no-image");
        List<String> marks = new ArrayList<>();
        ContainerSpec missing = new ContainerSpec("spire-test-no-such-image:TEST", List.of("true"), LINK, List.of());

        assertThrows(RuntimeException.class, () -> publish(missing, new HeldStart(() -> true, () -> marks.add("mark"))));

        assertEquals(List.of(), marks);
        assertTrue(units.runtime.publisherGone(run, permit));
    }

    @Test
    void withoutTheMarkNothingIsStarted() {
        nothingIsHere("no-mark");

        Finalization end = publish(reading("true"), new HeldStart(() -> true, () -> false));

        assertFalse(end.salvaged());
        assertEquals(List.of(), lines, "another owner has the publication, so this one reports no end");
        assertEquals("created", publisher().getState().getStatus());
    }

    @Test
    void aStoppedBuildGetsNoPublisher() {
        nothingIsHere("stopped");

        publish(reading("true"), new HeldStart(() -> false, () -> true));

        assertTrue(lines.getFirst().contains("PUBLICATION_CANCELLED"), lines.toString());
        assertEquals(0, units.left(run.runId()));
    }

    @Test
    void aStopAtTheStartKillsThePublisher() {
        nothingIsHere("stop-at-start");
        List<String> marks = new ArrayList<>();

        Finalization end = publish(reading("sleep 60"), new HeldStart(marks::isEmpty, () -> marks.add("mark")));

        assertNotEquals(0, end.exitCode());
    }

    /** A publisher that was started may have pushed: it is read to its end, and never made again. */
    @Test
    void aPublicationWithoutItsBuildOnlyReads() {
        nothingIsHere("only-read");
        ContainerSpec withoutItsBuild = StoredUnits.part("echo TEST-must-not-run", List.of());

        publish(withoutItsBuild, MAY_START);
        assertTrue(lines.getFirst().contains("PUBLICATION_CANCELLED"), lines.toString());
        assertEquals(0, units.left(run.runId()));

        publish(reading("echo TEST-pushed"), MAY_START);
        lines.clear();
        assertTrue(publish(withoutItsBuild, new HeldStart(() -> false, () -> false)).salvaged());
        assertEquals(List.of("TEST-pushed"), lines);
    }

    @Test
    void aLinkAndADiskAreRefusedTogether() {
        run = units.finished("both");
        int all = units.left(run.runId());
        ContainerSpec both = new ContainerSpec(StoredUnits.ALPINE, List.of("true"), LINK,
                List.of(Mount.readOnly("handoff", "/handoff")));

        assertThrows(IllegalArgumentException.class, () -> publish(both, MAY_START));

        assertEquals(all, units.left(run.runId()));
    }

    @Test
    void whatIsLeftOfAnotherBindingIsRefused() {
        nothingIsHere("other");
        publish(reading("true"), MAY_START);
        UUID next = UUID.randomUUID();

        assertThrows(IllegalStateException.class, () -> units.runtime.publishHeld(run, new HeldPublish(StoredUnits.OTHER,
                next, publication(reading("true")), lines::add, MAY_START)));

        assertTrue(units.runtime.publisherGone(run, next));
    }

    @Test
    void anEndedPublisherIsTakenBackAndTheNextOneIsNew() {
        nothingIsHere("take-back");
        units.runtime.takeBackPermit(run, StoredUnits.KEY, permit);
        publish(reading("echo TEST-first"), MAY_START);
        assertFalse(units.runtime.publisherGone(run, permit));
        assertThrows(IllegalStateException.class, () -> units.runtime.takeBackPermit(run, StoredUnits.OTHER, permit));

        units.runtime.takeBackPermit(run, StoredUnits.KEY, permit);

        assertTrue(units.runtime.publisherGone(run, permit));
        publish(reading("echo TEST-second"), MAY_START);
        assertEquals(List.of("TEST-first", "TEST-second"), lines);
    }

    @Test
    void aPublisherAtWorkIsNotTakenBack() throws Exception {
        nothingIsHere("take-back-early");
        CompletableFuture<Finalization> publishing = CompletableFuture.supplyAsync(() -> publish(reading("sleep 60"), MAY_START));
        StoredUnits.until(() -> units.isRunning(run.runId(), DockerRunRuntime.DELIVERY));

        assertThrows(IllegalStateException.class, () -> units.runtime.takeBackPermit(run, StoredUnits.KEY, permit));

        assertFalse(units.runtime.publisherGone(run, permit));
        units.runtime.cancel(run);
        publishing.get(30, TimeUnit.SECONDS);
    }

    private VerifyUnitSpec check(UUID attempt, String command) {
        Mount tree = Mount.writable(VerifyUnitSpec.VOLUME_PREFIX + attempt, VerifyUnitSpec.WORKSPACE_PATH);
        ContainerSpec prepare = new ContainerSpec(StoredUnits.ALPINE, List.of("sh", "-c",
                "echo '{\"event\":\"prepared\",\"head\":\"" + "b".repeat(40) + "\"}'"), LINK, List.of(tree));
        ContainerSpec line = new ContainerSpec(StoredUnits.ALPINE, List.of(command), Map.of(), List.of(tree),
                List.of("/bin/sh", "-c"));
        return new VerifyUnitSpec(run.runId(), attempt, prepare, List.of(line), EnterpriseEnvironment.NONE, 64L << 20,
                500_000_000L, 16L << 20, Duration.ofSeconds(90));
    }

    @Test
    void aBuildWithNothingHereIsChecked() {
        nothingIsHere("check");
        UUID attempt = UUID.randomUUID();

        VerifyRun checked = units.runtime.verifyHeld(run, StoredUnits.KEY, check(attempt, "env; exit 4"), () -> true);

        assertEquals(4, checked.checks().getFirst().exitCode());
        assertFalse(checked.checks().getFirst().tail().toString().contains("TEST-get-link"), "a check runs the branch's code");
        units.runtime.removeVerify(run, attempt);
        assertEquals(0, units.left(run.runId()));
    }

    /** A check is no unit, so nothing lists this build. It is found by its run. */
    @Test
    void theCheckOfABuildWithNothingHereCanBeStopped() throws Exception {
        nothingIsHere("check-cancel");
        CompletableFuture<VerifyRun> checking = CompletableFuture.supplyAsync(() ->
                units.runtime.verifyHeld(run, StoredUnits.KEY, check(UUID.randomUUID(), "sleep 60"), () -> true));
        StoredUnits.until(() -> units.containers(run.runId()).stream().anyMatch(found -> "running".equals(found.getState())
                && List.of(found.getNames()).stream().anyMatch(name -> name.matches(".*-check-\\d+$"))));
        assertTrue(units.runtime.discoverUnits().stream().noneMatch(unit -> unit.runId().equals(run.runId())));
        assertTrue(units.runtime.publicationHeld(run));

        units.runtime.cancel(run);

        assertEquals(137, checking.get(30, TimeUnit.SECONDS).checks().getFirst().exitCode());
    }
}
