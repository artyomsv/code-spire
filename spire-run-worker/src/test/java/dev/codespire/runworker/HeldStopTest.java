package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.VerifyRun;
import dev.codespire.runtime.VerifyUnitSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The sweep meets a kept build every five minutes, for days: what it stops, and what it says. */
class HeldStopTest {

    private static final String RUN = "TEST-run-kept";

    /** Holds one build; a cancel ends its process unless the process does not obey. */
    private static final class Arm extends WatchdogFixture.ListingRuntime implements PublicationRuntime {
        boolean isLive;
        boolean shouldObeyCancel = true;
        /** How many of the next looks fail. */
        int unreadableLooks;
        RuntimeException cancelFault;
        int cancels;

        @Override
        public boolean hasLiveProcess(RunHandle handle) {
            if (unreadableLooks > 0) {
                unreadableLooks--;
                throw new IllegalStateException("TEST-daemon-away");
            }
            return isLive;
        }

        @Override
        public void cancel(RunHandle handle) {
            cancels++;
            if (cancelFault != null) {
                throw cancelFault;
            }
            isLive = isLive && !shouldObeyCancel;
        }

        @Override
        public boolean publicationHeld(RunHandle handle) {
            return true;
        }

        @Override
        public RunHandle createHeld(RunUnitSpec spec, PublicationKey binding) {
            throw new AssertionError("the sweep creates nothing");
        }

        @Override
        public Finalization publishHeld(RunHandle handle, PublicationKey binding, UUID permit, RunUnitSpec spec,
                Consumer<String> lines, BooleanSupplier mayStart) {
            throw new AssertionError("the sweep publishes nothing");
        }

        @Override
        public void destroyHeld(RunHandle handle, PublicationKey binding) {
            throw new AssertionError("the sweep releases nothing");
        }

        @Override
        public VerifyRun verifyHeld(RunHandle handle, PublicationKey binding, VerifyUnitSpec spec,
                BooleanSupplier mayContinue) {
            throw new AssertionError("the sweep checks nothing");
        }

        @Override
        public void removeVerify(RunHandle handle, UUID attempt) {
            throw new AssertionError("the sweep removes no check");
        }
    }

    private final List<String> said = new ArrayList<>();

    private final List<Throwable> thrown = new ArrayList<>();

    private final Handler listener = new Handler() {
        @Override
        public void publish(LogRecord entry) {
            said.add(entry.getMessage());
            thrown.add(entry.getThrown());
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    };

    private final Logger log = Logger.getLogger(HeldStop.class.getName());

    private final Arm arm = new Arm();

    private final WatchdogFixture watchdog = new WatchdogFixture(arm, new RunDispatcherTest.FakeClaims(new ArrayList<>()));

    @BeforeEach
    void anAbandonedHeldBuild() {
        log.addHandler(listener);
        arm.units.add(new RunHandle(RUN, "TEST-unit"));
        watchdog.leases.abandoned(RUN);
    }

    @AfterEach
    void stopListening() {
        log.removeHandler(listener);
    }

    @Test
    void aKeptBuildWithNoProcessIsPassedByInSilence() {
        watchdog.sweep();
        watchdog.sweep();

        assertEquals(List.of(), said);
        assertEquals(2, arm.cancels, "the stop is asked for all the same: a wrong look must leave nothing running");
        assertEquals(List.of(), watchdog.reported);
    }

    @Test
    void aProcessThatStillRunsIsStoppedAndNamedOnce() {
        arm.isLive = true;

        watchdog.sweep();
        watchdog.sweep();

        assertEquals(List.of(HeldStop.STOPPED), said);
    }

    @Test
    void aProcessThatDoesNotStopIsNamedAtEverySweep() {
        arm.isLive = true;
        arm.shouldObeyCancel = false;

        watchdog.sweep();
        watchdog.sweep();

        assertEquals(List.of(HeldStop.STILL_RUNNING, HeldStop.STILL_RUNNING), said);
    }

    @Test
    void aBuildThatCannotBeLookedAtIsStoppedAndNotCalledStopped() {
        arm.unreadableLooks = 2;

        watchdog.sweep();

        assertEquals(1, arm.cancels);
        assertEquals(List.of(HeldStop.STILL_RUNNING), said);
        assertEquals("TEST-daemon-away", thrown.getFirst().getMessage(), "the fault goes with the line");
    }

    /** Nothing says that a process ran, so nothing may say that one was stopped. */
    @Test
    void aBuildThatCouldNotBeReadBeforeTheStopIsNotCalledStopped() {
        arm.unreadableLooks = 1;

        watchdog.sweep();

        assertEquals(1, arm.cancels);
        assertEquals(List.of(HeldStop.UNKNOWN_BEFORE), said);
    }

    @Test
    void aRefusedStopIsOneLineWithItsFault() {
        arm.isLive = true;
        arm.cancelFault = new IllegalStateException("TEST-refused");

        watchdog.sweep();

        assertEquals(List.of(HeldStop.STILL_RUNNING), said);
        assertEquals(List.of(arm.cancelFault), thrown);
    }

    @Test
    void aRefusedStopOfABuildWithNoProcessIsSaidToo() {
        arm.cancelFault = new IllegalStateException("TEST-refused");

        watchdog.sweep();

        assertEquals(List.of(HeldStop.STILL_RUNNING), said);
    }
}
