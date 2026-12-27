package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.JsonProcessingException;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.store.BuildStoreConnection;
import dev.codespire.contract.store.SealedBuildStore;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The database is away for a moment while a worker asks where the build is that a command needs (artyomsv/code-spire#680). */
@QuarkusTest
class HeldElsewhereFaultTest extends HeldElsewhereCase {

    private static final String CLAIM = "FROM runworker.run_claim";
    private static final String BUILD = "FROM runworker.work_run";
    private static final String ORDER = "held_place_order";

    private static final UUID STORE = UUID.randomUUID();

    private final AtomicInteger asked = new AtomicInteger();

    @AfterEach
    void forgetTheStore() throws SQLException {
        execute("DELETE FROM runworker.build_store WHERE id=?::uuid", STORE.toString());
    }

    /** What the orchestrator puts into the command of this check. */
    private SealedBuildStore sentWith(RunCommand.VerifyWork check) throws JsonProcessingException {
        BuildStoreConnection connection = BuildStoreCase.connection(STORE, 1);
        return new SealedBuildStore(STORE, 1, encryption.encryptString(mapper.writeValueAsString(connection),
                SealedBuildStore.aadForRun(check.runId())));
    }

    /** The store has the whole build. To ask it, a worker needs its keys, and this statement fails for the first two tries. */
    private StoredBuilds storeThatHasIt(String statement) {
        asked.set(0);
        DataSource failing = FailingDatabase.refusingWhile(dataSource, statement, () -> asked.incrementAndGet() < 3);
        StoredBuilds real = new StoredBuilds();
        real.objects = new HeldObjects();
        real.objects.dataSource = failing;
        real.stores = new BuildStores();
        real.stores.dataSource = failing;
        real.stores.mapper = mapper;
        real.stores.encryption = encryption;
        real.calls = new BuildStoreCalls() {
            @Override OptionalLong size(UUID storeId, String name) {
                real.stores.find(storeId);
                return OptionalLong.of(1);
            }
        };
        return real;
    }

    /** This statement fails for the first two tries of this host. */
    private void failsTwice(HostWorker host, String statement) {
        asked.set(0);
        HeldElsewhere elsewhere = host.stores.elsewhere;
        elsewhere.pause = Duration.ZERO;
        elsewhere.dataSource = FailingDatabase.refusingWhile(dataSource, statement, () -> asked.incrementAndGet() < 3);
        elsewhere.claims = new RunClaimStore();
        elsewhere.claims.dataSource = elsewhere.dataSource;
    }

    /** Before: the error left the consumer, and the item waited for a check that nobody had. */
    @Test
    void theRightHostDoesTheCommandWhenTheDatabaseAnswersAgain() {
        for (String statement : List.of(CLAIM, ORDER, BUILD)) {
            RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
            a.arm.passes.add(check.attemptId());
            failsTwice(a, statement);

            RunDispatcherTest.Delivery delivery = a.gets(check);

            assertTrue(asked.get() >= 3, statement);
            assertTrue(a.worker.checked.containsKey(check.attemptId()), statement);
            assertTrue(delivery.acked, statement);
            assertNull(delivery.nacked, statement);
        }
    }

    @Test
    void theWrongHostGivesItBackWhenTheDatabaseAnswersAgain() throws SQLException {
        RunCommand.ExecuteWorkRun build = fixture.waiting();
        failsTwice(b, BUILD);

        assertGivenBack(stepAfter(build), build, HOST_A);
    }

    /** Before: the first two faults left the consumer, and the others became "only host A has it", while the store has it. */
    @Test
    void aBuildInAStoreIsNotGivenBackForAFaultOfTheDatabase() throws SQLException, JsonProcessingException {
        for (String statement : List.of("SELECT store_id,object_key", "SELECT stored_bytes", "SELECT connection FROM",
                "INSERT INTO runworker.build_store")) {
            RunCommand.VerifyWork check = HeldBuildFixture.checkOf(stored());
            b.arm.passes.add(check.attemptId());
            b.stores.elsewhere.pause = Duration.ZERO;
            b.stores.elsewhere.stored = storeThatHasIt(statement);

            RunDispatcherTest.Delivery delivery = b.gets(check.withStore(sentWith(check)));

            assertTrue(asked.get() >= 3, statement);
            assertTrue(b.worker.checked.containsKey(check.attemptId()), statement);
            assertTrue(delivery.acked, statement);
            assertEquals(List.of(), givenBackBy(b), statement);
        }
    }

    /** Neither acknowledged nor refused, so the broker gives it to the next worker. */
    @Test
    void aDrainOrAStopEndsTheTriesAndLeavesTheCommand() {
        for (Runnable end : List.<Runnable>of(() -> b.dispatcher.hand.drain(), () -> b.worker.builds.registry.stop())) {
            RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
            asked.set(0);
            b.stores.elsewhere.pause = Duration.ZERO;
            b.stores.elsewhere.dataSource = FailingDatabase.refusingWhile(dataSource, BUILD, () -> {
                end.run();
                return asked.incrementAndGet() < 3;
            });

            RunDispatcherTest.Delivery delivery = b.gets(check);

            assertEquals(1, asked.get(), "no try after it");
            assertFalse(delivery.acked);
            assertNull(delivery.nacked);
            assertFalse(claims.taken(check.runId(), slotOf(check)));
            assertEquals(List.of(), saidBy(b));
            b = hostOn(emptyArm(), "TEST-host-b");
        }
    }
}
