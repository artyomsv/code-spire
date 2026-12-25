package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.runtime.RuntimeType;
import io.quarkus.test.junit.QuarkusTest;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

/** What a check's row still says when a worker stops, when its write fails, and when two workers read it at once. */
@QuarkusTest
class TwoWorkersGuardsTest extends TwoWorkersCase {

    /** The sibling checks on a thread of its own, which the test may interrupt as a pool does. */
    private Thread siblingChecks(RunCommand.VerifyWork check, Runnable afterwards) throws InterruptedException {
        Thread checking = Thread.ofPlatform().start(() -> {
            other.worker.check(check);
            afterwards.run();
        });
        until(() -> fixture.runtime.live.containsKey(check.attemptId()));
        return checking;
    }

    /** A stop interrupts the thread, and a connection pool may refuse an interrupted one. */
    @Test
    void anInterruptedThreadGivesItsCheckUpAndStaysInterrupted() throws Exception {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
        AtomicBoolean isStopSeen = new AtomicBoolean();
        Thread checking = siblingChecks(check, () -> isStopSeen.set(Thread.currentThread().isInterrupted()));
        other.verifies.dataSource = refusingAnInterruptedThread();

        other.worker.checks.registry.stop();
        checking.interrupt();
        checking.join(30_000);

        assertFalse(checking.isAlive());
        assertTrue(lists(verifies, check), "the next worker would wait until this one counts as dead");
        assertTrue(isStopSeen.get(), "the caller must still see the stop");
    }

    /** The check then waits for the stale time. The consumer has nobody to tell, so the log names the fault. */
    @Test
    void aCheckThatCannotBeGivenUpDoesNotFailTheConsumer() throws Exception {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
        Future<?> checking = threads.submit(() -> other.worker.check(check));
        until(() -> fixture.runtime.live.containsKey(check.attemptId()));
        other.verifies.dataSource = refusing();

        String logged = LoggedText.of(WorkVerifyWorker.class, () -> {
            other.worker.checks.registry.stop();
            fixture.runtime.live.get(check.attemptId()).countDown();
            assertDoesNotThrow(() -> checking.get(30, TimeUnit.SECONDS));
        });

        assertTrue(logged.contains(SQLException.class.getName()), logged);
        assertFalse(logged.contains("TEST database away"), "only the classes of a fault are logged");
        assertFalse(isReported(check));
        assertFalse(lists(verifies, check), "its owner still counts as alive");
    }

    /** The build can run in this worker too, and its own log lines come after the check. */
    @Test
    void theCredentialsOfTheBuildAreStillScrubbedAfterItsCheck() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        LiveSecrets.register(held.runId(), () -> new FakeRunFailures().scrubFor(held.execution()));
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(held);
        fixture.runtime.passes.add(check.attemptId());

        fixture.check(check);

        assertTrue(LiveSecrets.holds(held.runId()));
    }

    /** It ended by itself while a sibling was about to remove it. */
    @Test
    void aCheckThatFailedByItselfKeepsItsFailure() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(held);
        fixture.runtime.exitCode = 1;
        Future<?> checking = startsChecking(check);

        other.worker.build(fixture.retryOf(held));

        checking.get(30, TimeUnit.SECONDS);
        assertEquals("check_failed", reasonOf(check));
    }

    /** Both read the list, and the other one was first to take the check over. */
    @Test
    void aCheckThatWasTakenAfterTheListIsNotTouched() {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
        verifies.claim(check);
        ownerIsDead(check.runId());
        Sibling third = new Sibling();
        third.worker.checks.store = overtaken(third);

        third.worker.checks.recover();

        assertTrue(other.verifies.isMine(check.attemptId()), "the case this test is for");
        assertEquals(List.of(), fixture.runtime.removals);
    }

    private WorkVerifyStore overtaken(Sibling late) {
        WorkVerifyStore store = new WorkVerifyStore() {
            @Override public List<RunCommand.VerifyWork> endable(RuntimeType arm, Set<UUID> inHand) {
                List<RunCommand.VerifyWork> listed = super.endable(arm, inHand);
                listed.forEach(check -> other.verifies.takeOver(check.attemptId()));
                return listed;
            }
        };
        store.dataSource = dataSource;
        store.mapper = mapper;
        store.encryption = encryption;
        store.leases = late.leases;
        store.host = late.verifies.host;
        store.staleAfterSeconds = STALE_AFTER_SECONDS;
        return store;
    }

    @Test
    void theRemovalOfOneCheckSaysNothingOfAnother() {
        RunCommand.VerifyWork removed = HeldBuildFixture.checkOf(fixture.waiting());
        RunCommand.VerifyWork untouched = HeldBuildFixture.checkOf(fixture.waiting());
        verifies.claim(removed);
        verifies.claim(untouched);

        assertFalse(users.end(removed.runId(), List.of(removed.attemptId()), Duration.ofMillis(200)), "its row still runs");

        assertTrue(users.hasBegunToRemove(removed.attemptId()));
        assertFalse(users.hasBegunToRemove(untouched.attemptId()));
    }

    /** Without the mark the check would call its kill a failure of the code. */
    @Test
    void aRemovalThatCannotBeWrittenDownDoesNotBegin() {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
        verifies.claim(check);
        users.dataSource = refusingTheStatement("removal_began_at=now()");

        assertThrows(IllegalStateException.class,
                () -> users.end(check.runId(), List.of(check.attemptId()), Duration.ofMillis(200)));

        assertEquals(List.of(), fixture.runtime.removals);
    }

    private DataSource refusingAnInterruptedThread() {
        return proxied(DataSource.class, (method, arguments) -> {
            if (Thread.currentThread().isInterrupted()) {
                throw new SQLException("TEST interrupted");
            }
            return called(dataSource, method, arguments);
        });
    }

    private DataSource refusingTheStatement(String part) {
        return proxied(DataSource.class, (method, arguments) -> {
            Object answer = called(dataSource, method, arguments);
            return answer instanceof Connection connection ? refusingTheStatement(connection, part) : answer;
        });
    }

    private static Connection refusingTheStatement(Connection connection, String part) {
        return proxied(Connection.class, (method, arguments) -> {
            if ("prepareStatement".equals(method.getName()) && arguments[0].toString().contains(part)) {
                throw new SQLException("TEST statement refused");
            }
            return called(connection, method, arguments);
        });
    }

    private interface Call {
        Object of(Method method, Object[] arguments) throws Throwable;
    }

    private static <T> T proxied(Class<T> type, Call call) {
        return type.cast(Proxy.newProxyInstance(TwoWorkersGuardsTest.class.getClassLoader(), new Class<?>[]{type},
                (proxy, method, arguments) -> call.of(method, arguments)));
    }

    private static Object called(Object target, Method method, Object[] arguments) throws Throwable {
        try {
            return method.invoke(target, arguments);
        } catch (InvocationTargetException failed) {
            throw failed.getCause();
        }
    }
}
