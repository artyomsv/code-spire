package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.PublishEnd;
import dev.codespire.runtime.RunHandle;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** What the watchdog reports of a run whose publisher outlived its worker. */
class AbandonedPublicationTest {

    private static final String RUN = "run::github:TEST-acme/app:TEST-fix:1";

    private static final String PUSHED =
            "{\"event\":\"pushed\",\"ref\":\"refs/heads/spire/TEST\",\"changed\":[]}";

    private static AbandonedPublication publication(PublishEnd end, String... printed) {
        return AbandonedPublication.of(new RunLauncherTest.FakeRuntime() {
            @Override
            public PublishEnd abandonedPublication(RunHandle handle, Consumer<String> lines) {
                List.of(printed).forEach(lines);
                return end;
            }
        }, new RunHandle(RUN, "TEST-unit"));
    }

    @Test
    void aPushNobodyWaitedForIsReportedAndNotALostSandbox() {
        RunResult result = publication(PublishEnd.ended(), PUSHED).resultOf(RUN, "TEST-lost");

        RunResult.RunFinished finished = assertInstanceOf(RunResult.RunFinished.class, result);
        assertEquals("refs/heads/spire/TEST", finished.pushedRef());
        assertTrue(finished.agentUnobserved());
        assertNull(finished.tokenUsage(), "nothing measured it");
    }

    @Test
    void aSilentPublisherIsUnknownAndNotRetried() {
        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class,
                publication(PublishEnd.ended()).resultOf(RUN, "TEST-lost"));

        assertEquals("SALVAGE_FAILED", failed.cause());
        assertFalse(failed.retryable());
        assertNull(failed.facts().pushed());
    }

    @Test
    void aPublisherThatNeverRanPushedNothingAndMayBeRetried() {
        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class,
                publication(PublishEnd.notStarted("TEST-no room")).resultOf(RUN, "TEST-lost"));

        assertEquals("SANDBOX_LOST", failed.cause());
        assertTrue(failed.detail().contains("nothing was pushed") && failed.detail().contains("TEST-no room"),
                failed.detail());
        assertEquals(false, failed.facts().pushed());
    }

    @Test
    void aFailureThePublisherNamedKeepsItsCause() {
        String rejected = "{\"event\":\"failed\",\"cause\":\"PUSH_REJECTED\",\"detail\":\"TEST-ruleset\"}";

        assertEquals("PUSH_REJECTED", assertInstanceOf(RunResult.RunFailed.class,
                publication(PublishEnd.ended(), rejected).resultOf(RUN, "TEST-lost")).cause());
    }

    @Test
    void aFailureThePublisherNamedSaysOfThePushWhatThePublisherSaid() {
        String rejected = "{\"event\":\"failed\",\"cause\":\"PUSH_REJECTED\",\"detail\":\"TEST\",\"pushedBefore\":%s}";

        for (boolean pushedBefore : new boolean[] {true, false}) {
            RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class,
                    publication(PublishEnd.ended(), rejected.formatted(pushedBefore)).resultOf(RUN, "TEST-lost"));
            assertEquals(pushedBefore, failed.facts().pushed());
        }
    }

    @Test
    void aUnitWithNoPublicationOfItsOwnIsALostSandbox() {
        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class,
                publication(PublishEnd.beside()).resultOf(RUN, "TEST-lost"));

        assertEquals("SANDBOX_LOST", failed.cause());
        assertEquals("TEST-lost", failed.detail());
        assertNull(failed.facts().pushed(), "a publisher beside the agent may have pushed a checkpoint");
    }

    @Test
    void aRunningPublisherIsLeftAlone() {
        assertTrue(publication(PublishEnd.running()).isRunning());
    }

    /** Removing the unit on a failed read would lose the only word on a push. */
    @Test
    void anUnreadablePublicationIsLeftForTheNextSweep() {
        AbandonedPublication unreadable = AbandonedPublication.of(new RunLauncherTest.FakeRuntime() {
            @Override
            public PublishEnd abandonedPublication(RunHandle handle, Consumer<String> lines) {
                throw new IllegalStateException("TEST-api away");
            }
        }, new RunHandle(RUN, "TEST-unit"));

        assertTrue(unreadable.isRunning());
    }
}
