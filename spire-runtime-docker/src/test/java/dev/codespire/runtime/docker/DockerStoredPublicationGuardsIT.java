package dev.codespire.runtime.docker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.dockerjava.api.DockerClient;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.HeldPublish;
import dev.codespire.runtime.HeldStart;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.PublisherImages;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.runtime.StoreLink;
import dev.codespire.runtime.VerifyUnitSpec;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** What a publisher that another call left is worth to the next one, on a real daemon. The link is never called. */
class DockerStoredPublicationGuardsIT {
    private static final Map<String, String> LINK = Map.of(StoreLink.VARIABLE, "https://store.example.test/TEST-get-link");
    private static final HeldStart MAY_START = new HeldStart(() -> true, () -> true);
    private static final HeldStart MAY_NOT_START = new HeldStart(() -> false, () -> true);
    private static final HeldStart NOT_THE_OWNER = new HeldStart(() -> true, () -> false);
    private static final ContainerSpec WITHOUT_ITS_BUILD = StoredUnits.part("echo TEST-must-not-run", List.of());

    private final StoredUnits units = new StoredUnits();
    private final UUID permit = UUID.randomUUID();
    private final List<String> lines = new CopyOnWriteArrayList<>();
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

    private static RunUnitSpec publication(String runId, ContainerSpec publisher) {
        ContainerSpec unused = StoredUnits.part("true", List.of());
        return new RunUnitSpec(runId, unused, unused, publisher, EnterpriseEnvironment.NONE, EgressPolicy.OFF,
                64L << 20, 500_000_000L, 16L << 20, Duration.ofSeconds(30));
    }

    private static ContainerSpec reading(String script) {
        return new ContainerSpec(StoredUnits.ALPINE, List.of("sh", "-c", script), LINK, List.of());
    }

    private Finalization publish(ContainerSpec publisher, HeldStart start) {
        return units.runtime.publishHeld(run,
                new HeldPublish(StoredUnits.KEY, permit, publication(run.runId(), publisher), lines::add, start));
    }

    private String stateOfPublisher() {
        return units.byRole(run.runId(), DockerRunRuntime.DELIVERY).orElseThrow().getState().getStatus();
    }

    @Test
    void aMissingObjectPublisherCanPullBeforeCreation() {
        nothingIsHere("guard-pull");
        // Leave existing tags alone, including the image shared with the other tests.
        String image = List.of("alpine:3.21.3", "alpine:3.21.4", "alpine:3.22.1", "alpine:3.22.2").stream()
                .filter(tag -> units.runtime.inspectPublisherImage(tag) == PublisherImages.Presence.ABSENT)
                .findFirst().orElseThrow();
        ContainerSpec publisher = new ContainerSpec(image, List.of("sh", "-c", "echo TEST-missing"), LINK, List.of());
        try {
            Finalization end = units.runtime.publishHeld(run, new HeldPublish(StoredUnits.KEY, permit,
                    publication(run.runId(), publisher), lines::add, MAY_START, HeldPublish.StoredImage.ALLOW_PULL));
            assertTrue(end.salvaged(), end.detail());
            assertEquals(List.of("TEST-missing"), lines);
            assertEquals(PublisherImages.Presence.PRESENT, units.runtime.inspectPublisherImage(image));
        } finally {
            units.removeContainers(run.runId());
            if (units.runtime.inspectPublisherImage(image) == PublisherImages.Presence.PRESENT) {
                units.runtime.client().removeImageCmd(image).exec();
            }
        }
    }

    @Test
    void aPruneBeforeCreationCannotStartOrPullUnderTheClaim() {
        nothingIsHere("guard-pruned");
        ContainerSpec missing = new ContainerSpec("example.invalid/test-publisher:" + permit,
                List.of("true"), LINK, List.of());
        HeldStart start = new HeldStart(() -> true, () -> {
            throw new AssertionError("no publisher may be marked");
        });

        assertThrows(PublisherImages.Missing.class, () -> publish(missing, start));
        assertTrue(units.runtime.publisherGone(run, permit));
        assertTrue(lines.isEmpty());
    }

    /** A worker died between the create and the start. Nothing may start it for a stopped build, or without its build. */
    @Test
    void aPublisherThatWasNeverStartedStaysSoWithoutLeave() {
        nothingIsHere("guard-created");
        publish(reading("echo TEST-pushed"), NOT_THE_OWNER);

        for (HeldStart start : List.of(MAY_NOT_START, MAY_START)) {
            lines.clear();
            publish(start == MAY_START ? WITHOUT_ITS_BUILD : reading("echo TEST-pushed"), start);
            assertTrue(lines.getFirst().contains("PUBLICATION_CANCELLED"), lines.toString());
            assertEquals("created", stateOfPublisher());
        }
        units.runtime.takeBackPermit(run, StoredUnits.KEY, permit);
        assertTrue(units.runtime.publisherGone(run, permit));
    }

    /** It may be in the middle of its push, so a recovery that only reads must not stop it. */
    @Test
    void aPublisherAtWorkIsReadToItsEnd() throws Exception {
        nothingIsHere("guard-read");
        CompletableFuture<Finalization> first = CompletableFuture.supplyAsync(
                () -> publish(reading("sleep 5; echo TEST-pushed"), MAY_START));
        StoredUnits.until(() -> units.isRunning(run.runId(), DockerRunRuntime.DELIVERY));

        List<String> asked = new CopyOnWriteArrayList<>();
        Finalization read = publish(WITHOUT_ITS_BUILD,
                new HeldStart(() -> false, () -> asked.add("marked"), () -> true, () -> asked.add("found")));

        assertEquals(List.of("found"), asked, "the caller must know that this one may push");
        assertTrue(read.salvaged(), read.detail());
        assertEquals(0, read.exitCode());
        first.get(30, TimeUnit.SECONDS);
        assertEquals(List.of("TEST-pushed", "TEST-pushed"), lines);
    }

    /** Two workers can look for the publisher of one permit at the same time. */
    @Test
    void aPublisherThatAnotherCallMadeMeanwhileIsUsed() {
        nothingIsHere("guard-race");
        AtomicBoolean isMade = new AtomicBoolean();
        HeldStart meanwhile = new HeldStart(() -> {
            if (isMade.compareAndSet(false, true)) {
                publish(reading("echo TEST-pushed"), NOT_THE_OWNER);
            }
            return true;
        }, () -> true);

        Finalization end = publish(reading("echo TEST-pushed"), meanwhile);

        assertTrue(end.salvaged(), end.detail());
        assertEquals(List.of("TEST-pushed"), lines);
        assertEquals(1, units.containers(run.runId()).size());
    }

    /** The next worker finds it by its name and reads what it did. */
    @Test
    void aWorkerThatStopsLeavesThePublisherAtWork() throws Exception {
        nothingIsHere("guard-stop");
        AtomicReference<Finalization> end = new AtomicReference<>();
        AtomicBoolean isStopSeen = new AtomicBoolean();
        Thread publishing = Thread.ofPlatform().start(() -> {
            end.set(publish(reading("sleep 60"), MAY_START));
            isStopSeen.set(Thread.currentThread().isInterrupted());
        });
        StoredUnits.until(() -> units.isRunning(run.runId(), DockerRunRuntime.DELIVERY));
        Thread.sleep(1_000); // The start is seen before the wait begins.

        publishing.interrupt();
        publishing.join(30_000);

        assertFalse(end.get().salvaged());
        assertTrue(isStopSeen.get());
        assertEquals("running", stateOfPublisher());
    }

    /** Else a worker would take the publication as lost, although its publisher works. */
    @Test
    void aSilentDaemonHasNotSaidThatThePublisherIsGone() {
        nothingIsHere("guard-silent");
        DockerClient silent = (DockerClient) Proxy.newProxyInstance(DockerClient.class.getClassLoader(),
                new Class<?>[] {DockerClient.class}, (proxy, method, arguments) -> {
                    throw new IllegalStateException("TEST the daemon gives no answer");
                });

        assertThrows(RuntimeCallFailedException.class,
                () -> new DockerStoredPublication(units.runtime, silent).isGone(run, permit));
    }

    @Test
    void thePublicationOfAnotherRunIsRefused() {
        nothingIsHere("guard-other-run");
        RunUnitSpec other = publication(units.named("guard-other"), reading("true"));

        assertThrows(IllegalArgumentException.class, () -> units.runtime.publishHeld(run,
                new HeldPublish(StoredUnits.KEY, permit, other, lines::add, MAY_START)));

        assertEquals(0, units.left(other.runId()));
    }

    /** Docker would make an empty volume of that name, and its publisher would read an empty build. */
    @Test
    void aPublisherThatMountsTheDiskNeedsTheUnit() {
        nothingIsHere("guard-no-disk");
        ContainerSpec publisher = StoredUnits.part("true", List.of(Mount.readOnly("handoff", "/handoff")));

        assertThrows(IllegalStateException.class, () -> publish(publisher, MAY_START));

        assertEquals(0, units.left(run.runId()));
    }

    private VerifyUnitSpec check(ContainerSpec prepare, UUID attempt) {
        ContainerSpec line = new ContainerSpec(StoredUnits.ALPINE, List.of("true"), Map.of(),
                List.of(treeOf(attempt)), List.of("/bin/sh", "-c"));
        return new VerifyUnitSpec(run.runId(), attempt, prepare, List.of(line), EnterpriseEnvironment.NONE, 64L << 20,
                500_000_000L, 16L << 20, Duration.ofSeconds(90));
    }

    private static Mount treeOf(UUID attempt) {
        return Mount.writable(VerifyUnitSpec.VOLUME_PREFIX + attempt, VerifyUnitSpec.WORKSPACE_PATH);
    }

    @Test
    void aCheckUnderAnotherBindingIsRefused() {
        nothingIsHere("guard-check-binding");
        publish(reading("true"), MAY_START);
        int all = units.left(run.runId());
        UUID attempt = UUID.randomUUID();
        VerifyUnitSpec check = check(new ContainerSpec(StoredUnits.ALPINE, List.of("true"), LINK, List.of(treeOf(attempt))),
                attempt);

        assertThrows(IllegalStateException.class, () -> units.runtime.verifyHeld(run, StoredUnits.OTHER, check, () -> true));

        assertEquals(all, units.left(run.runId()));
    }

    /** A check that reads the disk still needs a build that has ended. */
    @Test
    void aBuildAtWorkIsNotCheckedFromItsDisk() {
        run = units.started("guard-check-early", "sleep 60");
        int all = units.left(run.runId());
        UUID attempt = UUID.randomUUID();
        VerifyUnitSpec check = check(StoredUnits.part("true",
                List.of(Mount.readOnly(VerifyUnitSpec.HANDOFF, "/handoff"), treeOf(attempt))), attempt);

        assertThrows(IllegalStateException.class, () -> units.runtime.verifyHeld(run, StoredUnits.KEY, check, () -> true));

        assertEquals(all, units.left(run.runId()));
    }
}
