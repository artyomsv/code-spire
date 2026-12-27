package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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

/** Finished builds on a real daemon and in a real store. */
abstract class StoredBuildCase extends WorkItemRunFixture {
    static S3TestServer server;

    @Inject
    WorkVerifyWorker checks;

    final UUID storeId = UUID.randomUUID();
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
            update("DELETE FROM runworker.work_guest WHERE run_id=?", run);
        }
        update("DELETE FROM runworker.build_store WHERE id=CAST(? AS uuid)", storeId.toString());
    }

    void update(String sql, String value) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, value);
            ps.executeUpdate();
        }
    }

    SealedBuildStore storeFor(String runId) throws Exception {
        return storeFor(runId, S3TestServer.BUILDS_KEYS.secretKey());
    }

    SealedBuildStore storeFor(String runId, String secretKey) throws Exception {
        StoreConnection open = server.connection(S3TestServer.BUCKET, S3TestServer.BUILDS_KEYS);
        BuildStoreConnection connection = new BuildStoreConnection(storeId, 1, open.location().endpoint(),
                open.location().region(), open.location().bucket(), open.location().pathPrefix(), open.location().pathStyle(),
                open.keys().accessKey(), secretKey);
        return new SealedBuildStore(storeId, 1,
                encryption.encryptString(mapper.writeValueAsString(connection), SealedBuildStore.aadForRun(runId)));
    }

    /** Built, sent, and with nothing left on this daemon. */
    RunCommand.ExecuteWorkRun onlyInTheStore(String suffix) throws Exception {
        RunCommand.ExecuteWorkRun command = command(suffix);
        execute(command.withStore(storeFor(command.runId())));
        assertEquals(HeldIn.store(storeId).at("docker"), readyOf(command).heldIn(), "the store has it: " + readyOf(command).heldIn());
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

    RunResult.RunWorkReady readyOf(RunCommand.ExecuteWorkRun command) {
        RunResult.RunWorkReady ready = store.find(command.runId()).orElseThrow().ready();
        assertNotNull(ready);
        return ready;
    }

    /** Every container, volume and network of the run. */
    static String resources(RunCommand.ExecuteWorkRun command) {
        String filter = "label=dev.codespire.runId=" + command.runId();
        return (TestImages.docker("ps", "-aq", "--filter", filter)
                + TestImages.docker("volume", "ls", "-q", "--filter", filter)
                + TestImages.docker("network", "ls", "-q", "--filter", filter)).strip();
    }

    void publish(RunCommand.ExecuteWorkRun command) throws Exception {
        control.onControl(verifiedTestPermit(command, readyOf(command)).withStore(storeFor(command.runId())));
    }

    /** Checks the held build with commands that pass on what its agent made. */
    void assertChecked(RunCommand.ExecuteWorkRun command, SealedBuildStore holder) {
        RunCommand.VerifyWork check = new RunCommand.VerifyWork(command.runId(), command.work(), UUID.randomUUID(),
                readyOf(command).head(), List.of("test \"$(cat TEST-result.txt)\" = TEST-prepared-work",
                        "! env | grep -q SPIRE_STORE"), 120).withStore(holder);

        checks.execute(Message.of((RunCommand) check, () -> CompletableFuture.completedFuture(null)), check)
                .toCompletableFuture().join();

        RunVerification.RunWorkVerified result = checked.get(check.attemptId());
        assertNotNull(result);
        assertTrue(result.verification().passed(), result.verification().toString());
    }
}
