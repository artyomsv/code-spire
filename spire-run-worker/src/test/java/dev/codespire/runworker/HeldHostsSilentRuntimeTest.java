package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.codespire.runtime.RunHandle;
import io.quarkus.test.junit.QuarkusTest;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** A daemon that takes the question for its units and does not answer it. */
@QuarkusTest
class HeldHostsSilentRuntimeTest extends HeldBuildCase {
    /** Far below the limit of a test, and long enough for a slow machine to start the thread that asks. */
    private static final Duration SHORT = Duration.ofSeconds(2);

    private final HeldBuildArm arm = new HeldBuildArm(new CopyOnWriteArrayList<>(List.of("TEST-unit-of-a-run")),
            new CopyOnWriteArrayList<>());
    private final AtomicInteger questions = new AtomicInteger();
    private final CountDownLatch answers = new CountDownLatch(1);

    /** Its client does not end when it is interrupted. After 40 s it does end, so that a test without a limit can fail. */
    private void isSilent() {
        arm.duringTheList = () -> {
            questions.incrementAndGet();
            long end = System.nanoTime() + Duration.ofSeconds(40).toNanos();
            boolean isAnswered = false;
            while (!isAnswered && System.nanoTime() < end) {
                try {
                    isAnswered = answers.await(1, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    // As a read from a socket does.
                }
            }
        };
    }

    @Test
    @Timeout(30)
    void theQuestionEndsAndTheNextOneWaitsForNoAnswerButAsksAgainAfterIt() throws InterruptedException {
        RuntimeQuestion question = new RuntimeQuestion();
        isSilent();
        try {
            assertThrows(IllegalStateException.class, () -> question.ask(arm::discoverUnits, SHORT));
            assertThrows(IllegalStateException.class, () -> question.ask(arm::discoverUnits, Duration.ofDays(1)));
            assertEquals(1, questions.get(), "each sweep would leave one more thread");
        } finally {
            answers.countDown();
        }

        until(() -> isAnswered(question));
    }

    private boolean isAnswered(RuntimeQuestion question) {
        try {
            return question.ask(arm::discoverUnits, Duration.ofSeconds(10))
                    .equals(List.of(new RunHandle("TEST-unit-of-a-run", "TEST-unit")));
        } catch (IllegalStateException theFirstOneStillEnds) {
            return false;
        }
    }

    @Test
    @Timeout(30)
    void theStartGoesOnAndHoldsNoConnectionMeanwhile() throws SQLException {
        String old = fixture.waiting().runId();
        execute("UPDATE runworker.work_run SET held_on=NULL WHERE run_id=?", old);
        HeldHosts hosts = new HeldHosts();
        AtomicInteger open = new AtomicInteger();
        List<Integer> openDuringTheQuestion = new CopyOnWriteArrayList<>();
        hosts.dataSource = counted(open);
        hosts.host = TestHosts.of(arm, TestHosts.APPLICATION, "off"); // So that only a listed unit gives a name.
        hosts.runtime = arm;
        hosts.listLimit = SHORT;
        isSilent();
        Runnable silent = arm.duringTheList;
        arm.duringTheList = () -> {
            openDuringTheQuestion.add(open.get());
            silent.run();
        };

        try {
            hosts.start(null);
        } finally {
            answers.countDown();
        }

        assertEquals(List.of(0), openDuringTheQuestion);
        assertEquals(0, open.get());
    }

    /** The database of the tests, with a count of the connections that are open. */
    private DataSource counted(AtomicInteger open) {
        return (DataSource) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {DataSource.class},
                (proxy, method, arguments) -> {
                    Object answer = method.invoke(dataSource, arguments);
                    if (!(answer instanceof Connection connection)) {
                        return answer;
                    }
                    open.incrementAndGet();
                    return counted(connection, open);
                });
    }

    private Connection counted(Connection connection, AtomicInteger open) {
        return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {Connection.class},
                (proxy, method, arguments) -> {
                    if (method.getName().equals("close")) {
                        open.decrementAndGet();
                    }
                    try {
                        return method.invoke(connection, arguments);
                    } catch (InvocationTargetException failure) {
                        throw failure.getCause();
                    }
                });
    }
}
