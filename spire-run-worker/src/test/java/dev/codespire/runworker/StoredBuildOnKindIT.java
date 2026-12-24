package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.store.HeldIn;
import dev.codespire.contract.work.WorkPublicationPermit;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.VerifyRun;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Every reader of a build whose disk is gone, one after the other: a check, a next build and the publisher. */
@Tag("kind")
class StoredBuildOnKindIT extends BuildStoreKindCase {
    private static final UUID DELIVERY = UUID.fromString("00000000-0000-4000-8000-000000000683");

    private final FakeDeclinedPermits declined = new FakeDeclinedPermits();
    private RunCommand.ExecuteWorkRun build;
    private RunResult.RunWorkReady ready;
    private RunResult ended;

    @Test
    void aBuildWithoutItsDiskIsCheckedContinuedAndPublished() {
        build = command(RUN);
        ready = launched(build, adds("TEST-new.txt"));
        assertTrue(arm.dropKeptWork(unitOf(RUN), key()));
        assertFalse(arm.checkpointReadable(unitOf(RUN)));
        assertTrue(arm.publicationHeld(unitOf(RUN)));

        aCheckReadsIt();
        aNextBuildStartsFromIt();
        aPermitGoesBackWhileTheStoreIsSilent();
        theNextPermitOfTheSameDeliveryPublishes();
    }

    private PublicationKey key() {
        return new PublicationKey(build.work().publicationKey());
    }

    private HeldUnitSuccessors successors() {
        RunUnitBuilder builder = builder();
        HeldUnitSuccessors successors = new HeldUnitSuccessors();
        successors.credentials = builder.credentials;
        successors.enterprise = builder.enterprise;
        successors.publisherImage = builder.publisherImage;
        successors.maxWallClockSeconds = builder.maxWallClockSeconds;
        successors.reads = reads();
        return successors;
    }

    private void aCheckReadsIt() {
        RunCommand.VerifyWork check = new RunCommand.VerifyWork(RUN, build.work(), UUID.randomUUID(), ready.head(),
                List.of("test -f TEST-new.txt"), 300);

        VerifyRun run = arm.verifyHeld(unitOf(RUN), key(), successors().verifyUnit(build, check), () -> true);

        assertEquals(VerifyRun.Prepare.PREPARED, run.prepare(), run.toString());
        assertEquals(0, run.checks().getFirst().exitCode(), run.toString());
        arm.removeVerify(unitOf(RUN), check.attemptId());
    }

    /** Its agent fails when the first build's file is not there. */
    private void aNextBuildStartsFromIt() {
        RunCommand.ExecuteWorkRun next = command(NEXT);
        RunCommand.ExecuteWorkRun continued = next.withExecution(next.execution().fromCheckpoint(RUN, ready.head()));

        RunResult.RunWorkReady after = launched(continued, "test -f /workspace/TEST-new.txt && { " + adds("TEST-next.txt") + "; }");

        assertEquals(HeldIn.store(STORE), after.heldIn());
        assertFalse(saved.get(NEXT).init().environment().containsKey("SPIRE_STORE_GET_URL"), "a link is in no saved unit");
    }

    private void publish(int seconds) {
        Instant now = Instant.now();
        RunCommand.PublishWorkRun permit = new RunCommand.PublishWorkRun(RUN, new WorkPublicationPermit(build.work(), DELIVERY,
                ready.head(), now.minusSeconds(1), now.plusSeconds(seconds), List.of()), scm(RUN));
        WorkRunStore.Held held = held(permit);
        HeldPublication publication = new HeldPublication(publisher(held), arm);
        publication.publish(held, unitOf(RUN));
        publication.cleanUp(RUN);
    }

    private WorkRunStore.Held held(RunCommand.PublishWorkRun permit) {
        return new WorkRunStore.Held(build, saved.get(RUN), "TEST-unit", "publishing", ready, ended, permit, Instant.now());
    }

    private WorkRunWorker publisher(WorkRunStore.Held held) {
        WorkRunWorker worker = worker();
        worker.successors = successors();
        worker.failures = new FakeRunFailures();
        worker.declined = declined;
        worker.store = new WorkRunStore() {
            @Override public boolean revoked(RunCommand.ExecuteWorkRun execution) {
                return false;
            }

            @Override public void terminal(RunResult result) {
                ended = result;
            }

            @Override public Optional<Held> find(String id) {
                return Optional.of(held(held.permit()));
            }

            @Override public void released(String id) { }
        };
        return worker;
    }

    private void aPermitGoesBackWhileTheStoreIsSilent() {
        server.pause();
        try {
            publish(100);
        } finally {
            server.resume();
        }

        assertNull(ended, "the build must wait");
        assertEquals(1, declined.unreported().size());
        assertFalse(origin.hasBranch(BRANCH));
        assertTrue(arm.publicationHeld(unitOf(RUN)));
    }

    /** The mark and the pod of the first permit are gone, or this one would only read that end again. */
    private void theNextPermitOfTheSameDeliveryPublishes() {
        publish(300);

        RunResult.RunFinished finished = assertInstanceOf(RunResult.RunFinished.class, ended);
        assertEquals("refs/heads/" + BRANCH, finished.pushedRef());
        assertEquals(ready.head(), origin.commitOf(BRANCH));
        assertTrue(arm.discoverUnits().stream().noneMatch(handle -> handle.runId().equals(RUN)), "the unit is released");
    }
}
