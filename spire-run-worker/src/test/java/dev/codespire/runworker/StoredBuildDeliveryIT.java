package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunVerification;
import dev.codespire.contract.store.BuildStoreConnection;
import dev.codespire.contract.store.HeldIn;
import dev.codespire.contract.store.SealedBuildStore;
import dev.codespire.objectstore.S3TestServer;
import dev.codespire.objectstore.StoreConnection;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A finished build on a real daemon and a real store: it is sent, its unit goes, and it is used from the store. */
@QuarkusTest
class StoredBuildDeliveryIT extends WorkItemRunFixture {
    private static S3TestServer server;

    @Inject
    WorkVerifyWorker checks;

    private final UUID storeId = UUID.randomUUID();
    private final Map<UUID, RunVerification.RunWorkVerified> checked = new ConcurrentHashMap<>();

    @BeforeAll
    static void startStore() {
        server = S3TestServer.start();
    }

    @AfterAll
    static void stopStore() {
        if (server != null) {
            server.close();
        }
    }

    @BeforeEach
    void recordChecks() {
        QuarkusMock.installMockForType(new RunVerificationReporter() {
            @Override public boolean report(RunVerification result) {
                if (result instanceof RunVerification.RunWorkVerified verified) {
                    checked.put(verified.verification().attemptId(), verified);
                }
                return true;
            }
        }, RunVerificationReporter.class);
    }

    @AfterEach
    void forgetTheStore() throws SQLException {
        for (String run : ids) {
            update("DELETE FROM runworker.work_verify WHERE run_id=?", run);
            update("DELETE FROM runworker.work_publication_declined WHERE run_id=?", run);
        }
        update("DELETE FROM runworker.build_store WHERE id=CAST(? AS uuid)", storeId.toString());
    }

    private void update(String sql, String value) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, value);
            ps.executeUpdate();
        }
    }

    private SealedBuildStore storeFor(String runId) throws Exception {
        StoreConnection open = server.connection(S3TestServer.BUCKET, S3TestServer.BUILDS_KEYS);
        BuildStoreConnection connection = new BuildStoreConnection(storeId, 1, open.location().endpoint(),
                open.location().region(), open.location().bucket(), open.location().pathPrefix(), open.location().pathStyle(),
                open.keys().accessKey(), open.keys().secretKey());
        return new SealedBuildStore(storeId, 1,
                encryption.encryptString(mapper.writeValueAsString(connection), SealedBuildStore.aadForRun(runId)));
    }

    /** Built, sent, and with nothing left on this daemon. */
    private RunCommand.ExecuteWorkRun onlyInTheStore(String suffix) throws Exception {
        RunCommand.ExecuteWorkRun command = command(suffix);
        execute(command.withStore(storeFor(command.runId())));
        assertEquals(HeldIn.store(storeId), readyOf(command).heldIn(), "the store has it: " + readyOf(command).heldIn());
        assertFalse(resources(command).isEmpty(), "over http the disk stays until nobody can write the object any more");
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (!resources(command).isEmpty()) {
            assertTrue(System.nanoTime() < deadline, "the unit was not removed: " + resources(command));
            update("UPDATE runworker.work_run SET stored_at=now()-interval '1 day',release_checked_at=NULL WHERE run_id=?",
                    command.runId());
            worker.recover();
        }
        return command;
    }

    private RunResult.RunWorkReady readyOf(RunCommand.ExecuteWorkRun command) {
        RunResult.RunWorkReady ready = store.find(command.runId()).orElseThrow().ready();
        assertNotNull(ready);
        return ready;
    }

    /** Every container, volume and network of the run. */
    private static String resources(RunCommand.ExecuteWorkRun command) {
        String filter = "label=dev.codespire.runId=" + command.runId();
        return (TestImages.docker("ps", "-aq", "--filter", filter)
                + TestImages.docker("volume", "ls", "-q", "--filter", filter)
                + TestImages.docker("network", "ls", "-q", "--filter", filter)).strip();
    }

    private void publish(RunCommand.ExecuteWorkRun command) throws Exception {
        control.onControl(verifiedTestPermit(command, readyOf(command)).withStore(storeFor(command.runId())));
    }

    @Test
    void aBuildWithNothingHereIsPublishedOnce() throws Exception {
        RunCommand.ExecuteWorkRun command = onlyInTheStore("stored-permit");
        String branch = command.execution().branch();
        assertFalse(origin.hasBranch(branch));

        publish(command);

        RunResult.RunFinished finished = assertInstanceOf(RunResult.RunFinished.class,
                store.find(command.runId()).orElseThrow().terminal());
        assertEquals("refs/heads/" + branch, finished.pushedRef());
        assertEquals(readyOf(command).head(), origin.commitOf(branch));
        assertEquals("1", origin.contentOf(branch, "TEST-build-count"));
        assertEquals(1, builds.get());
        assertEquals("", resources(command), "the publisher goes too");
    }

    /** Nothing was claimed and nothing was made, so the next permit finds the build as it was. */
    @Test
    void aSilentStoreKeepsTheBuildForTheNextPermit() throws Exception {
        RunCommand.ExecuteWorkRun command = onlyInTheStore("stored-silent");
        server.pause();
        try {
            publish(command);
        } finally {
            server.resume();
        }
        assertEquals("ready", store.find(command.runId()).orElseThrow().state());
        assertEquals("", resources(command));
        assertFalse(origin.hasBranch(command.execution().branch()));

        publish(command);

        assertEquals(readyOf(command).head(), origin.commitOf(command.execution().branch()));
    }

    /** As after a worker that died before it wrote down what its publisher did, and a clean-up of ended containers. */
    @Test
    void aPublisherThatIsGoneWithWhatItDidIsNotMadeAgain() throws Exception {
        RunCommand.ExecuteWorkRun command = onlyInTheStore("stored-pruned");
        publish(command);
        assertInstanceOf(RunResult.RunFinished.class, store.find(command.runId()).orElseThrow().terminal());

        update("UPDATE runworker.work_run SET state='publishing',final_result=NULL,final_sent_at=NULL,release_pending=false,"
                + "released_at=NULL WHERE run_id=?", command.runId());
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (store.find(command.runId()).orElseThrow().terminal() == null) {
            assertTrue(System.nanoTime() < deadline, "no recovery ended the publication");
            worker.recover();
        }

        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class,
                store.find(command.runId()).orElseThrow().terminal());
        assertTrue(failed.detail().contains("PUBLICATION_UNKNOWN"), failed.detail());
        assertEquals("", resources(command), "no second publisher");
    }

    @Test
    void aBuildWithNothingHereIsChecked() throws Exception {
        RunCommand.ExecuteWorkRun command = onlyInTheStore("stored-check");
        RunCommand.VerifyWork check = new RunCommand.VerifyWork(command.runId(), command.work(), UUID.randomUUID(),
                readyOf(command).head(), List.of("test \"$(cat TEST-result.txt)\" = TEST-prepared-work",
                        "! env | grep -q SPIRE_STORE"), 120).withStore(storeFor(command.runId()));

        checks.execute(Message.of((RunCommand) check, () -> CompletableFuture.completedFuture(null)), check)
                .toCompletableFuture().join();

        RunVerification.RunWorkVerified result = checked.get(check.attemptId());
        assertNotNull(result);
        assertTrue(result.verification().passed(), result.verification().toString());
        assertEquals("", resources(command), "the check leaves nothing");
    }

    @Test
    void aBuildContinuesFromOneWithNothingHere() throws Exception {
        RunCommand.ExecuteWorkRun first = onlyInTheStore("stored-first");
        RunCommand.ExecuteWorkRun fresh = command("stored-next");
        RunCommand.ExecuteWorkRun next = new RunCommand.ExecuteWorkRun(
                fresh.execution().fromCheckpoint(first.runId(), readyOf(first).head()), fresh.work());

        execute(next.withStartStore(storeFor(next.runId())));

        assertNull(store.find(next.runId()).orElseThrow().terminal());
        assertNull(readyOf(next).heldIn(), "it asked for no store of its own");
        control.onControl(verifiedTestPermit(next, readyOf(next)));
        assertEquals("2", origin.contentOf(next.execution().branch(), "TEST-build-count"));
    }
}
