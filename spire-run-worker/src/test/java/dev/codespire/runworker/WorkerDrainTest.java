package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.runtime.StartupEvent;
import io.smallrye.health.SmallRyeHealth;
import io.smallrye.health.SmallRyeHealthReporter;
import jakarta.annotation.Priority;
import jakarta.enterprise.event.Observes;
import jakarta.interceptor.Interceptor;
import jakarta.json.Json;
import java.io.IOException;
import java.lang.reflect.Parameter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/** When a drain begins, what it does, and when it ends. The races of its files are in {@link DrainRequestRacesTest}. */
class WorkerDrainTest extends WorkerDrainCase {

    @Test
    void nothingHappensUntilItIsAsked() {
        drain.look();

        assertEquals(List.of(), done);
        assertFalse(hand.isDraining());
    }

    @Test
    void itRefusesNewWorkThenOffersNoSlotsThenLeavesTheGroups() throws IOException {
        DrainRequestFiles asked = ask();

        drain.look();

        assertEquals(List.of("status, draining true", "leave"), done);
        assertTrue(asked.isTaken());
    }

    @Test
    void itEndsOnlyWhenNothingIsInHand() throws IOException {
        hand.enter("TEST-run");
        DrainRequestFiles asked = ask();

        drain.look();
        drain.look();
        assertFalse(asked.isAnswered(), "the stop that follows would cut the run");

        hand.leave("TEST-run");
        drain.look();
        assertEquals(WorkerDrain.DRAINED, asked.answer());
        assertEquals(2, done.size(), "each later look only waits: " + done);
    }

    /** It ends with the broker's answer, or with the time of whoever asked: {@link DrainScriptTest} has that one. */
    @Test
    void itDoesNotEndBeforeEachAnswerIsSent() throws IOException {
        hand.owe("TEST-run");
        DrainRequestFiles asked = ask();

        drain.look();
        assertFalse(asked.isAnswered(), "the broker has not taken the end of TEST-run");

        hand.paid("TEST-run");
        drain.look();
        assertEquals(WorkerDrain.DRAINED, asked.answer());
    }

    @Test
    void anIdleWorkerIsDrainedAtTheFirstLook() throws IOException {
        DrainRequestFiles asked = ask();

        drain.look();

        assertEquals(WorkerDrain.DRAINED, asked.answer());
    }

    @Test
    void aHeartbeatPastItsLimitEndsItAndSaysWhatIsLeft() throws IOException {
        hand.enter("TEST-run");
        DrainRequestFiles asked = ask();
        drain.look();

        theHeartbeatIsPastItsLimit();
        drain.look();

        assertTrue(asked.answer().contains("heartbeat") && asked.answer().contains("TEST-run"), asked.answer());
    }

    @Test
    void anIdleWorkerIsDrainedWhateverItsHeartbeatSays() throws IOException {
        theHeartbeatIsPastItsLimit();
        DrainRequestFiles asked = ask();

        drain.look();

        assertEquals(WorkerDrain.DRAINED, asked.answer());
    }

    /** Whoever waits with no script reads the log. It looks each second, so it must not say the same each time. */
    @Test
    void theLogSaysOnceWhenItIsDrainedAndWhenWorkComesAfterThat() throws IOException {
        ask();
        assertTrue(lookedAndLogged().contains("is drained"));
        assertEquals("", lookedAndLogged());

        hand.owe("TEST-permit"); // It was given back, and the broker has not taken that yet.
        assertTrue(lookedAndLogged().contains("has work again"));
        assertEquals("", lookedAndLogged());

        hand.paid("TEST-permit");
        assertTrue(lookedAndLogged().contains("is drained"));
    }

    /** Whoever asked stops the worker now. Until somebody has the answer, a permit is used here. */
    @Test
    void onlyAnAnswerThatWasWrittenEndsThePublications() throws IOException {
        boolean[] isRefused = {true};
        uses(new DrainRequests(directory) {
            @Override
            Answer answer(Path request, String text) {
                return isRefused[0] ? Answer.NOT_WRITTEN : super.answer(request, text);
            }
        });
        ask();

        drain.look();
        assertTrue(hand.during("TEST-publication", () -> { }));

        isRefused[0] = false;
        drain.look();
        assertFalse(hand.during("TEST-publication", () -> { }));
    }

    /** It still takes new work, so "nothing is left" would be true for a moment only. */
    @Test
    void anIdleWorkerThatIsNotLiveIsNotCalledDrained() throws IOException {
        isDown = true;
        DrainRequestFiles asked = ask();

        drain.look();

        assertFalse(hand.isDraining());
        assertTrue(asked.answer().contains("nothing was drained"), asked.answer());
    }

    /** Then the restart by the probe is under way, and the stop needs the time. */
    @Test
    void aWorkerThatIsNotLiveDoesNotDrain() throws IOException {
        isDown = true;
        hand.enter("TEST-run");
        DrainRequestFiles asked = ask();

        drain.look();

        assertEquals(List.of(), done);
        assertFalse(hand.isDraining());
        assertTrue(asked.answer().contains("liveness is down") && asked.answer().contains("TEST-run"), asked.answer());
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
        DrainRequestFiles asked = ask();
        drain.look();

        isDown = true;
        drain.look();

        assertFalse(asked.isAnswered(), "the runs go on, whatever became of a channel");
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

    /** A container that starts again keeps its files, and the question of the last process must not drain this one. */
    @Test
    void theOldFilesGoBeforeAnythingCanLook() throws IOException {
        DrainRequestFiles old = ask();
        drain.requests = new DrainRequests(directory); // Of a process that has just begun.

        drain.look();
        assertFalse(old.isTaken(), "a look before the start is over takes nothing");
        drain.open(new StartupEvent());
        assertTrue(Files.notExists(old.directory()), "and the start removes it");
        drain.look();

        assertFalse(hand.isDraining());
        assertEquals(List.of(), done);
    }

    /** The channels start at that priority, and a look may come soon after. */
    @Test
    void theStartOfTheApplicationRemovesThemBeforeTheChannelsBegin() throws NoSuchMethodException {
        Parameter event = WorkerDrain.class.getDeclaredMethod("open", StartupEvent.class).getParameters()[0];

        assertTrue(event.isAnnotationPresent(Observes.class), "or nobody calls it");
        assertTrue(event.getAnnotation(Priority.class).value() < Interceptor.Priority.LIBRARY_BEFORE);
    }
}
