package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.runtime.StartupEvent;
import io.smallrye.health.SmallRyeHealth;
import io.smallrye.health.SmallRyeHealthReporter;
import jakarta.annotation.Priority;
import jakarta.interceptor.Interceptor;
import jakarta.json.Json;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The drain's own rules, on fakes. What it does to a whole worker is in {@link DrainWithWorkTest}. */
class WorkerDrainTest {

    @TempDir
    Path directory;

    private final List<String> done = new ArrayList<>();

    private final WorkInHand hand = new WorkInHand();

    private final WorkerDrain drain = new WorkerDrain();

    private boolean isDown;

    @BeforeEach
    void wire() {
        drain.directory = directory;
        drain.hand = hand;
        drain.heartbeat = HeartbeatLivenessTest.started();
        drain.isNotLive = () -> isDown;
        drain.status = new RunWorkerStatusReporter() {
            @Override
            public synchronized void report() {
                done.add("status, draining " + hand.isDraining());
            }
        };
        drain.channels = new RunChannels() {
            @Override
            void leaveAll() {
                done.add("leave");
            }
        };
    }

    private void ask() throws IOException {
        Files.createFile(directory.resolve(WorkerDrain.ASKED));
    }

    private boolean has(String file) {
        return Files.exists(directory.resolve(file));
    }

    private String answer() throws IOException {
        return Files.readString(directory.resolve(WorkerDrain.ENDED));
    }

    @Test
    void nothingHappensUntilItIsAsked() {
        drain.look();

        assertEquals(List.of(), done);
        assertFalse(hand.isDraining());
        assertFalse(has(WorkerDrain.SEEN) || has(WorkerDrain.ENDED));
    }

    @Test
    void itRefusesNewWorkThenOffersNoSlotsThenLeavesTheGroups() throws IOException {
        ask();

        drain.look();

        assertEquals(List.of("status, draining true", "leave"), done);
        assertTrue(has(WorkerDrain.SEEN));
    }

    @Test
    void itEndsOnlyWhenNothingIsInHand() throws IOException {
        hand.enter("TEST-run");
        ask();

        drain.look();
        drain.look();
        assertFalse(has(WorkerDrain.ENDED), "the stop that follows would cut the run");

        hand.leave("TEST-run");
        drain.look();
        assertEquals("", answer(), "a text would say that the drain failed");
        assertEquals(2, done.size(), "each later look only waits: " + done);
    }

    @Test
    void anIdleWorkerIsDrainedAtTheFirstLook() throws IOException {
        ask();

        drain.look();

        assertEquals("", answer());
    }

    @Test
    void aHeartbeatPastItsLimitEndsItAndSaysWhatIsLeft() throws IOException {
        hand.enter("TEST-run");
        ask();
        drain.look();

        drain.heartbeat.clock = HeartbeatLivenessTest.at(HeartbeatLivenessTest.LIMIT.plusSeconds(1));
        drain.look();

        assertTrue(answer().contains("heartbeat") && answer().contains("TEST-run"), answer());
    }

    @Test
    void anIdleWorkerIsDrainedWhateverItsHeartbeatSays() throws IOException {
        drain.heartbeat.clock = HeartbeatLivenessTest.at(HeartbeatLivenessTest.LIMIT.plusSeconds(1));
        ask();

        drain.look();

        assertEquals("", answer());
    }

    /** A delivery that is approved after the drain is still made. */
    @Test
    void workThatComesAfterTheEndTakesTheAnswerBackUntilItIsDone() throws IOException {
        ask();
        drain.look();
        assertEquals("", answer());

        hand.during("TEST-publication", () -> {
            drain.look();
            assertFalse(has(WorkerDrain.ENDED), "whoever asks again would hear that nothing is left");
        });
        drain.look();

        assertEquals("", answer());
        assertEquals(2, done.size(), "the drain does not begin again: " + done);
    }

    /** It looks each second, so what it says at each look would fill the log. */
    @Test
    void anAnswerIsTakenBackOnceForEachPublication() throws IOException {
        ask();
        drain.look();
        assertEquals("", lookedAndLogged(), "nothing came after the end");

        hand.during("TEST-publication", () -> {
            assertTrue(lookedAndLogged().contains("has work again"), "guards the guard: this log is read");
            assertEquals("", lookedAndLogged());
        });
    }

    private String lookedAndLogged() {
        return LoggedText.of(WorkerDrain.class, drain::look);
    }

    /** The script takes a file that it sees for the whole answer, so half of one must never be there. */
    @Test
    void anAnswerThatCannotBeWrittenIsNotThereAndEndsNoLook() throws IOException {
        Files.createDirectory(directory.resolve(WorkerDrain.ENDED + ".part"));
        ask();

        assertDoesNotThrow(drain::look);

        assertFalse(has(WorkerDrain.ENDED));
    }

    @Test
    void aReasonIsNotTakenBack() throws IOException {
        isDown = true;
        hand.enter("TEST-run");
        ask();
        drain.look();
        String reason = answer();

        drain.look();

        assertEquals(reason, answer());
        assertFalse(hand.isDraining());
    }

    /** It still takes new work, so "nothing is left" would be true for a moment only. */
    @Test
    void anIdleWorkerThatIsNotLiveIsNotCalledDrained() throws IOException {
        isDown = true;
        ask();

        drain.look();

        assertFalse(hand.isDraining());
        assertTrue(answer().contains("nothing was drained"), answer());
    }

    /** Then the restart by the probe is under way, and the stop needs the time. */
    @Test
    void aWorkerThatIsNotLiveDoesNotDrain() throws IOException {
        isDown = true;
        hand.enter("TEST-run");
        ask();

        drain.look();

        assertEquals(List.of(), done);
        assertFalse(hand.isDraining());
        assertTrue(answer().contains("liveness is down") && answer().contains("TEST-run"), answer());
    }

    /** The other tests set the answer themselves, so only this one shows what a worker asks. */
    @Test
    void itAsksForTheLivenessThatAProbeIsTold() {
        assertTrue(asks("DOWN"));
        assertFalse(asks("UP"));
    }

    private static boolean asks(String liveness) {
        WorkerDrain unset = new WorkerDrain();
        unset.health = new SmallRyeHealthReporter() {
            @Override
            public SmallRyeHealth getLiveness() {
                return new SmallRyeHealth(Json.createObjectBuilder().add("status", liveness).build());
            }
        };
        return unset.isNotLive.getAsBoolean();
    }

    @Test
    void aLivenessThatGoesDownLaterDoesNotEndIt() throws IOException {
        hand.enter("TEST-run");
        ask();
        drain.look();

        isDown = true;
        drain.look();

        assertFalse(has(WorkerDrain.ENDED), "the runs go on, whatever became of a channel");
    }

    @Test
    void aLivenessThatCannotBeReadDoesNotStopTheDrain() throws IOException {
        drain.isNotLive = () -> {
            throw new IllegalStateException("TEST no answer");
        };
        ask();

        drain.look();

        assertTrue(hand.isDraining());
    }

    @Test
    void theFilesOfTheLastProcessGoAtTheStart() throws IOException {
        for (String file : List.of(WorkerDrain.ASKED, WorkerDrain.SEEN, WorkerDrain.ENDED)) {
            Files.createFile(directory.resolve(file));
        }

        drain.clean(null);
        drain.look();

        assertFalse(has(WorkerDrain.ASKED) || has(WorkerDrain.SEEN) || has(WorkerDrain.ENDED));
        assertFalse(hand.isDraining());
    }

    /** Else a new process would take no work, for ever, because of a question to the last one. */
    @Test
    void aQuestionThatCannotBeDeletedIsNotAnswered() throws IOException {
        Files.createDirectories(directory.resolve(WorkerDrain.ASKED).resolve("TEST-not-empty"));

        drain.clean(null);
        drain.look();

        assertFalse(hand.isDraining());
    }

    @Test
    void theOldFilesGoBeforeAnythingCanLook() throws NoSuchMethodException {
        Priority priority = WorkerDrain.class.getDeclaredMethod("clean", StartupEvent.class).getParameters()[0]
                .getAnnotation(Priority.class);

        assertTrue(priority.value() < Interceptor.Priority.LIBRARY_BEFORE);
    }
}
