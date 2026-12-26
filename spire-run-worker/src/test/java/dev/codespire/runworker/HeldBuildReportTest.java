package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import io.quarkus.test.junit.QuarkusTest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** When the report of a permit that was given back goes out, on the real tables, and what the next permit then finds. */
@QuarkusTest
class HeldBuildReportTest extends HeldBuildCase {
    private static final String SILENT = "{\"event\":\"failed\",\"cause\":\"STORE_UNAVAILABLE\",\"detail\":\"TEST\"}";

    /** The arm works on the removal of the old publisher from the first of these to the second. */
    private final CountDownLatch removing = new CountDownLatch(1);
    private final CountDownLatch removed = new CountDownLatch(1);
    private RunCommand.ExecuteWorkRun held;
    private RunCommand.PublishWorkRun permit;

    @BeforeEach
    void aBuildWhoseStoreIsSilent() {
        fixture.runtime.publisher = mayStart -> SILENT;
        fixture.runtime.takesBack = attempt -> {
            removing.countDown();
            HeldBuildFixture.await(removed);
        };
        held = fixture.waiting();
        permit = permitOf(held);
    }

    private List<RunWorkStoreUnavailable> reports() {
        return fixture.reported.stream().filter(RunWorkStoreUnavailable.class::isInstance)
                .map(RunWorkStoreUnavailable.class::cast).filter(report -> report.runId().equals(held.runId())).toList();
    }

    private long publications() {
        return fixture.events.stream().filter(event -> event.startsWith("published")).count();
    }

    /** The orchestrator takes a report only while the permit lives, and the removal can take a minute. */
    @Test
    void theReportDoesNotWaitForTheRemoval() throws Exception {
        Future<?> publishing = threads.submit(() -> fixture.builds.publish(permit));
        try {
            HeldBuildFixture.await(removing);

            assertEquals(List.of(FakeDeclinedPermits.reportOf(permit)), reports());
        } finally {
            removed.countDown();
        }
        publishing.get(30, TimeUnit.SECONDS);
    }

    /** The report brings the next permit, and that one is lost while a thread has the build in hand. */
    @Test
    void theReportWaitsUntilTheBuildIsOutOfHand() {
        removed.countDown();
        List<Integer> sentEarly = new ArrayList<>();
        fixture.builds.registry = new RunRegistry() {
            @Override public void forget(String runId) {
                assertTrue(declined.isDeclined(permit), "the row is committed already");
                fixture.builds.flushResults();
                sentEarly.add(reports().size());
                super.forget(runId);
            }
        };

        fixture.builds.publish(permit);

        assertEquals(List.of(0), sentEarly);
        assertEquals(List.of(FakeDeclinedPermits.reportOf(permit)), reports());
    }

    /** Two publishers of one build must never be there at once. A permit that cannot wait so long is asked for again. */
    @Test
    void aPermitThatComesDuringTheRemovalGoesBack() throws Exception {
        CountDownLatch declining = new CountDownLatch(1);
        DeclinedPermits impatient = new DeclinedPermits() {
            @Override boolean decline(RunCommand.PublishWorkRun request, String cause) {
                declining.countDown();
                return super.decline(request, cause);
            }
        };
        impatient.dataSource = dataSource;
        impatient.host = TestHosts.of(fixture.runtime, TestHosts.APPLICATION);
        impatient.clearWait = Duration.ofMillis(200);
        fixture.builds.declined = impatient;
        RunCommand.PublishWorkRun next = later(permit);
        Future<?> first = threads.submit(() -> fixture.builds.publish(permit));
        Future<?> second;
        try {
            HeldBuildFixture.await(removing);
            second = threads.submit(() -> fixture.builds.publish(next));
            HeldBuildFixture.await(declining);
        } finally {
            removed.countDown();
        }
        first.get(30, TimeUnit.SECONDS);
        second.get(30, TimeUnit.SECONDS);

        assertEquals(1, publications(), "the second permit reached no publisher");
        assertEquals("ready", rowOf(held).state());
        assertEquals(List.of(FakeDeclinedPermits.reportOf(permit),
                FakeDeclinedPermits.reportOf(next, RunWorkStoreUnavailable.PUBLISHER_NOT_READY)), reports());

        fixture.runtime.publisher = mayStart -> HeldBuildFixture.PUSHED;
        fixture.builds.publish(later(next));
        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
    }
}
