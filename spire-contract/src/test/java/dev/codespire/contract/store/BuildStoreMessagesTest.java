package dev.codespire.contract.store;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.HarnessPayer;
import dev.codespire.contract.work.WorkPublicationPermit;
import dev.codespire.contract.work.WorkRunBinding;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Where a finished build is kept, on every message that says it. */
class BuildStoreMessagesTest {

    private static final ObjectMapper JSON = JsonMapper.builder().addModule(new JavaTimeModule()).build();

    private static final WorkRunBinding WORK = new WorkRunBinding("TEST-item", 1, UUID.randomUUID(), "a".repeat(64));

    private static final SealedBuildStore STORE = new SealedBuildStore(UUID.randomUUID(), 3, "TEST-ciphertext");

    private static final SealedBuildStore EARLIER = new SealedBuildStore(UUID.randomUUID(), 1, "TEST-ciphertext-2");

    @Test
    void aBuildKeepsBothStoresThroughEveryRebuild() throws Exception {
        RunCommand.ExecuteWorkRun build = new RunCommand.ExecuteWorkRun(
                execution().fromCheckpoint("TEST-previous", "b".repeat(40)), WORK).withStore(STORE).withStartStore(EARLIER);

        RunCommand.ExecuteWorkRun rebuilt = build.withExecution(build.execution()).requiringCheckpoint().allowingEmpty()
                .withMergedBaseTip(null);

        assertEquals(STORE, rebuilt.store());
        assertEquals(EARLIER, rebuilt.startStore());
        assertNull(rebuilt.withStore(null).store());
        assertEquals(EARLIER, rebuilt.withStore(null).startStore(), "one store does not take the other with it");
        assertNull(rebuilt.withoutStores().store());
        assertNull(rebuilt.withoutStores().startStore());
        assertEquals(rebuilt, rebuilt.withoutStores().withStore(STORE).withStartStore(EARLIER), "and nothing else goes");
        assertEquals(rebuilt, JSON.readValue(JSON.writeValueAsString((RunCommand) rebuilt), RunCommand.class));
    }

    @Test
    void onlyABuildFromACheckpointReadsOneFromAStore() {
        RunCommand.ExecuteWorkRun fromBase = new RunCommand.ExecuteWorkRun(execution(), WORK);

        assertThrows(IllegalArgumentException.class, () -> fromBase.withStartStore(STORE));
    }

    @Test
    void aCheckAndAPublicationNameTheirStore() throws Exception {
        RunCommand check = new RunCommand.VerifyWork("TEST-run", WORK, UUID.randomUUID(), "b".repeat(40),
                List.of("TEST-check"), 60).withStore(STORE);
        RunCommand publication = publication().withStore(STORE);

        assertEquals(check, JSON.readValue(JSON.writeValueAsString(check), RunCommand.class));
        assertEquals(publication, JSON.readValue(JSON.writeValueAsString(publication), RunCommand.class));
        RunCommand.PublishWorkRun landFix = publication().withStore(STORE).withPermit(
                publication().permit().onExistingBranch("d".repeat(40), null));
        assertEquals(STORE, landFix.store(), "a land fix's permit does not lose the store");
        assertEquals("d".repeat(40), landFix.permit().expectedRemoteHead());
    }

    /** An older orchestrator says no end, and the worker then counts from the message. */
    @Test
    void aCheckKeepsItsEndAndAnOlderOneHasNone() throws Exception {
        RunCommand.VerifyWork check = new RunCommand.VerifyWork("TEST-run", WORK, UUID.randomUUID(), "b".repeat(40),
                List.of("TEST-check"), 60).endingAt(Instant.EPOCH).withStore(STORE);

        assertEquals(Instant.EPOCH, check.expiresAt(), "the store does not take the end with it");
        assertEquals(STORE, check.endingAt(Instant.EPOCH).store());
        assertEquals(check, JSON.readValue(JSON.writeValueAsString((RunCommand) check), RunCommand.class));
        assertNull(older(check, "expiresAt").expiresAt());
    }

    /** A wither that forgets it would make each answer to this build look like one from an old worker. */
    @Test
    void aBuildKeepsTheMomentOfItsSendThroughEveryRebuild() throws Exception {
        java.time.Instant sent = java.time.Instant.EPOCH.plusSeconds(680);
        RunCommand.ExecuteWorkRun build = new RunCommand.ExecuteWorkRun(execution(), WORK).sentAt(sent);

        RunCommand.ExecuteWorkRun rebuilt = build.withMergedBaseTip(null).allowingEmpty().withStore(STORE).withStartStore(null).withoutStores()
                .withExecution(execution().fromCheckpoint("TEST-previous", "b".repeat(40))).requiringCheckpoint();

        assertEquals(sent, rebuilt.dispatchedAt());
        assertEquals(rebuilt, JSON.readValue(JSON.writeValueAsString((RunCommand) rebuilt), RunCommand.class));
        assertNull(older(build, "dispatchedAt").dispatchedAt());
    }

    /** What an orchestrator from before this change sent, and a spec that a worker stored then. */
    @Test
    void anOlderMessageMeansTheDisk() throws Exception {
        RunCommand.ExecuteWorkRun build = older(new RunCommand.ExecuteWorkRun(execution(), WORK), "store", "startStore");
        assertNull(build.store());
        assertNull(build.startStore());
        assertNull(older(new RunCommand.VerifyWork("TEST-run", WORK, UUID.randomUUID(), "b".repeat(40),
                List.of("TEST-check"), 60), "store").store());
        assertNull(older(publication(), "store").store());

        ObjectNode ready = JSON.valueToTree((RunResult) ready().withHeldIn(HeldIn.store(STORE.id())));
        ready.remove("heldIn");
        assertNull(((RunResult.RunWorkReady) JSON.treeToValue(ready, RunResult.class)).heldIn());
    }

    @Test
    void theReadyKeepsItsPlaceThroughEveryRebuild() throws Exception {
        RunResult.RunWorkReady stored = ready().withHeldIn(HeldIn.store(STORE.id()));

        RunResult.RunWorkReady rebuilt = stored.withStepSummary(null).withStartFromHead(null).withEmpty(false)
                .withEgress(List.of()).withPayer((HarnessPayer) null);

        assertEquals(HeldIn.store(STORE.id()), rebuilt.heldIn());
        assertEquals(rebuilt, JSON.readValue(JSON.writeValueAsString((RunResult) rebuilt), RunResult.class));
    }

    /** Callers from before a build could be in a build store still compile, and say no place. */
    @Test
    void aReadyWithoutAPlaceIsStillMade() {
        RunResult.RunWorkReady ready = new RunResult.RunWorkReady("TEST-run", WORK, "b".repeat(40), List.of(), null, 7,
                null, null, false, List.of(), null);

        assertNull(ready.heldIn());
        assertEquals(7, ready.activeWallSeconds());
    }

    @Test
    void aPlaceIsADiskOrANamedStore() {
        assertThrows(IllegalArgumentException.class, () -> new HeldIn(HeldIn.Kind.STORE, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> new HeldIn(HeldIn.Kind.DISK, STORE.id(), null, null));
        assertThrows(IllegalArgumentException.class, () -> new HeldIn(HeldIn.Kind.STORE, STORE.id(), null, "no_time"));
        assertThrows(IllegalArgumentException.class, () -> HeldIn.disk("https://store.invalid/?X-Amz-Signature=TEST"));
        assertEquals("no_time", HeldIn.disk("no_time").why());
    }

    @Test
    void theListOfStoresAndTheDelayedDeliveryTravel() throws Exception {
        BuildStoreNotice notice = new BuildStoresCurrent(List.of(STORE, EARLIER), List.of(UUID.randomUUID()));
        RunResult delayed = new RunWorkStoreUnavailable("TEST-run", UUID.randomUUID(), Instant.EPOCH);

        assertEquals(notice, JSON.readValue(JSON.writeValueAsString(notice), BuildStoreNotice.class));
        assertEquals(delayed, JSON.readValue(JSON.writeValueAsString(delayed), RunResult.class));
        assertEquals(new BuildStoresCurrent(List.of(), List.of()), new BuildStoresCurrent(null, null));
    }

    @Test
    void anImagePullIdentifiesTheExactPermitOnRunResults() throws Exception {
        Instant issued = Instant.parse("2026-12-01T10:20:30.123456Z");
        RunWorkStoreUnavailable report = new RunWorkStoreUnavailable("TEST-run", UUID.randomUUID(), issued,
                RunWorkStoreUnavailable.PUBLISHER_IMAGE_PULL);

        String message = JSON.writerFor(RunResult.class).writeValueAsString(report);

        assertEquals("RunWorkStoreUnavailable", JSON.readTree(message).path("type").asText());
        RunWorkStoreUnavailable read = (RunWorkStoreUnavailable) JSON.readValue(message, RunResult.class);
        assertEquals(report, read);
        assertEquals("publisher_image_pull", read.cause());
        assertFalse(read.blamesTheStore());
    }

    /** An older run worker says no cause, and it gave a permit back for a silent store. A newer one may know more causes. */
    @Test
    void onlyADelayWithoutACauseBlamesTheStore() throws Exception {
        RunWorkStoreUnavailable notReady = new RunWorkStoreUnavailable("TEST-run", UUID.randomUUID(), Instant.EPOCH,
                RunWorkStoreUnavailable.PUBLISHER_NOT_READY);
        ObjectNode json = JSON.valueToTree((RunResult) notReady);

        assertEquals(notReady, JSON.treeToValue(json, RunResult.class));
        assertFalse(notReady.blamesTheStore());
        json.put("cause", "TEST_a_later_cause");
        assertFalse(((RunWorkStoreUnavailable) JSON.treeToValue(json, RunResult.class)).blamesTheStore());
        json.putNull("cause");
        assertTrue(((RunWorkStoreUnavailable) JSON.treeToValue(json, RunResult.class)).blamesTheStore());
        json.remove("cause");
        assertTrue(((RunWorkStoreUnavailable) JSON.treeToValue(json, RunResult.class)).blamesTheStore());
    }

    @Test
    void noTextFormHoldsAKeyOrAnAddress() {
        BuildStoreConnection open = new BuildStoreConnection(UUID.randomUUID(), 1, "https://store.invalid", "",
                "TEST-bucket", "TEST/builds", true, "TEST-ACCESS-KEY", "TEST-SECRET");

        for (String secret : List.of("TEST-ACCESS-KEY", "TEST-SECRET", "store.invalid")) {
            assertFalse(open.toString().contains(secret), open.toString());
        }
        assertFalse(publication().withStore(STORE).toString().contains("TEST-ciphertext"));
        assertFalse(publication().withStore(STORE).toString().contains("TEST-scm"));
        assertFalse(new RunCommand.ExecuteWorkRun(execution(), WORK).withStore(STORE).toString().contains("TEST-ciphertext"));
    }

    @Test
    void theObjectIsNamedAfterItsRunAndDoesNotQuoteIt() {
        String name = HeldObjectName.of("TEST-run");

        assertTrue(name.matches("[0-9a-f]{64}/handoff\\.v1"), name);
        assertEquals(name, HeldObjectName.of("TEST-run"));
        assertNotEquals(name, HeldObjectName.of("TEST-run-2"));
        assertThrows(IllegalArgumentException.class, () -> HeldObjectName.of(" "));
    }

    @SuppressWarnings("unchecked")
    private static <T extends RunCommand> T older(T command, String... absent) throws Exception {
        ObjectNode json = JSON.valueToTree(command);
        json.remove(List.of(absent));
        return (T) JSON.treeToValue(json, RunCommand.class);
    }

    private static RunResult.RunWorkReady ready() {
        return new RunResult.RunWorkReady("TEST-run", WORK, "b".repeat(40), List.of(), null, 0);
    }

    private static RunCommand.PublishWorkRun publication() {
        return new RunCommand.PublishWorkRun("TEST-run", new WorkPublicationPermit(WORK, UUID.randomUUID(),
                "b".repeat(40), Instant.EPOCH, Instant.EPOCH.plusSeconds(60), List.of()), "TEST-scm");
    }

    private static RunCommand.ExecuteRun execution() {
        return new RunCommand.ExecuteRun("TEST-run", new RepoRef("TEST-ws", "TEST-repo"),
                "https://forge.example.test/TEST.git", "main", "a".repeat(40), "spire/work-TEST", "TEST prompt", "codex",
                "TEST-model", "TEST-image", List.of(), 60, "TEST-scm", "TEST-harness");
    }
}
