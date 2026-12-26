package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Several callers, a caller that gives up, a restart and a disk that refuses: one test for each race of the files. */
class DrainRequestRacesTest extends WorkerDrainCase {

    /** Else a worker that was only slow would drain later, when nobody expects it. */
    @Test
    void aRequestThatItsCallerTookBackIsNotSeen() throws IOException {
        assertTrue(ask().withdraw());

        drain.look();

        assertFalse(hand.isDraining());
    }

    @Test
    void aRequestThatTheWorkerTookCannotBeTakenBack() throws IOException {
        hand.enter("TEST-run");
        DrainRequestFiles asked = ask();
        drain.look();

        assertFalse(asked.withdraw(), "the script would say that nobody answered, of a worker that drains");
    }

    @Test
    void aCallerThatTakesItsRequestBackLeavesTheOthersAlone() throws IOException {
        DrainRequestFiles impatient = ask();
        DrainRequestFiles other = ask();
        assertTrue(impatient.withdraw());

        drain.look();

        assertFalse(impatient.isAnswered());
        assertEquals(WorkerDrain.DRAINED, other.answer());
    }

    @Test
    void everyCallerGetsAnAnswerOfItsOwnAndTheDrainBeginsOnce() throws IOException {
        hand.enter("TEST-run");
        DrainRequestFiles first = ask();
        drain.look();
        DrainRequestFiles second = ask();
        drain.look();
        assertFalse(first.isAnswered() || second.isAnswered());

        hand.leave("TEST-run");
        drain.look();

        assertEquals(WorkerDrain.DRAINED, first.answer());
        assertEquals(WorkerDrain.DRAINED, second.answer());
        assertEquals(2, done.size(), "the drain began twice: " + done);
    }

    /** A permit that came after the end was given back, say, and the broker has not taken that yet. */
    @Test
    void whoAsksAfterTheEndHearsOfWorkThatCameSince() throws IOException {
        ask();
        drain.look();

        DrainRequestFiles later = ask();

        hand.owe("TEST-permit");
        drain.look();
        assertFalse(later.isAnswered(), "it would hear that nothing is left");
        hand.paid("TEST-permit");
        drain.look();

        assertEquals(WorkerDrain.DRAINED, later.answer());
    }

    /** Without the lock a publication could begin between the look at the hand and the answer, which would then be false. */
    @Test
    void nothingBeginsWhileTheAnswerIsWritten() throws IOException {
        List<Boolean> locked = new ArrayList<>();
        uses(new DrainRequests(directory) {
            @Override
            Answer answer(Path request, String text) {
                locked.add(Thread.holdsLock(hand));
                return super.answer(request, text);
            }
        });
        ask();

        drain.look();

        assertEquals(List.of(true), locked);
    }

    @Test
    void aReasonIsForItsOwnCallerOnly() throws IOException {
        isDown = true;
        DrainRequestFiles refused = ask();
        drain.look();
        String reason = refused.answer();

        isDown = false;
        DrainRequestFiles later = ask();
        drain.look();

        assertEquals(reason, refused.answer());
        assertEquals(WorkerDrain.DRAINED, later.answer(), "the worker is live again, so it drains");
    }

    /** A restart by the liveness probe calls the script too, and the drain that runs must not hold its stop. */
    @Test
    void aCallerInADrainWhoseWorkerIsNotLiveDoesNotWait() throws IOException {
        hand.enter("TEST-run");
        DrainRequestFiles first = ask();
        drain.look();
        isDown = true;
        DrainRequestFiles second = ask();

        drain.look();

        assertFalse(first.isAnswered());
        assertTrue(second.answer().contains("this worker drains") && second.answer().contains("TEST-run"), second.answer());
    }

    @Test
    void aDrainedWorkerSaysSoWhateverItsLivenessIs() throws IOException {
        ask();
        drain.look();
        isDown = true;
        DrainRequestFiles later = ask();

        drain.look();

        assertEquals(WorkerDrain.DRAINED, later.answer());
    }

    /** The script takes a file that it sees for the whole answer, so half of one must never be there. */
    @Test
    void anAnswerThatCannotBeWrittenIsWrittenAtTheNextLook() throws IOException {
        DrainRequestFiles asked = ask();
        Path inTheWay = Files.createDirectory(asked.directory().resolve(DrainRequests.ANSWER + ".part"));

        assertDoesNotThrow(drain::look);
        assertFalse(asked.isAnswered());

        Files.delete(inTheWay);
        drain.look();
        assertEquals(WorkerDrain.DRAINED, asked.answer());
    }

    @Test
    void aReasonThatCannotBeWrittenIsWrittenAtTheNextLook() throws IOException {
        isDown = true;
        DrainRequestFiles asked = ask();
        Path inTheWay = Files.createDirectory(asked.directory().resolve(DrainRequests.ANSWER + ".part"));
        drain.look();
        assertFalse(asked.isAnswered());

        Files.delete(inTheWay);
        drain.look();

        assertTrue(asked.answer().contains("nothing was drained"), asked.answer());
    }

    /** The caller ended by itself. Without this the worker would try to answer it for ever. */
    @Test
    void aCallerThatIsGoneIsNotAnsweredForEver() throws IOException {
        DrainRequests files = new DrainRequests(directory);

        assertEquals(DrainRequests.Answer.NOBODY_WAITS,
                files.answer(directory.resolve(DrainRequests.PREFIX + "TEST-gone"), "TEST"));
    }

    private void looksAndNamesTheAnswersIn(List<Path> answered) {
        uses(new DrainRequests(directory) {
            @Override
            Answer answer(Path request, String text) {
                answered.add(request);
                return super.answer(request, text);
            }
        });
    }

    /** Its call was ended, or its time was over. Nobody stops this worker now, so it still makes the deliveries that come. */
    @Test
    void aCallerThatIsGoneClosesNothing() throws IOException {
        List<Path> answered = new ArrayList<>();
        looksAndNamesTheAnswersIn(answered);
        hand.enter("TEST-run");
        DrainRequestFiles gone = ask();
        drain.look();
        gone.end();

        hand.leave("TEST-run");
        drain.look();
        drain.look();

        assertEquals(List.of(gone.directory()), answered, "it is asked for once");
        assertTrue(hand.during("TEST-publication", () -> { }), "nobody was told, so no stop follows");
    }

    /** Each of them gets its answer, whatever became of the one before. */
    @Test
    void oneCallerThatWaitsIsEnoughBesideOneThatIsGone() throws IOException {
        hand.enter("TEST-run");
        DrainRequestFiles first = ask();
        drain.look();
        DrainRequestFiles second = ask();
        drain.look();
        DrainRequestFiles gone = ask();
        drain.look();
        gone.end();

        hand.leave("TEST-run");
        drain.look();

        assertEquals(WorkerDrain.DRAINED, first.answer());
        assertEquals(WorkerDrain.DRAINED, second.answer());
        assertFalse(hand.during("TEST-publication", () -> { }), "its stop would cut the publication");
    }

    @Test
    void theRequestsOfTheLastProcessGoAtTheStart() throws IOException {
        DrainRequestFiles old = ask();

        drain.open(null);
        assertFalse(Files.exists(old.directory()));
        drain.look();

        assertFalse(hand.isDraining());
    }

    /** Else a new process would take no work, for ever, because of a question to the last one. */
    @Test
    void anOldRequestThatCannotBeDeletedIsNeverAnsweredAndANewOneIs() throws IOException {
        DrainRequestFiles old = ask();
        drain.requests = new DrainRequests(directory) {
            @Override
            void remove(Path file) throws IOException {
                throw new IOException("TEST refused");
            }
        };

        drain.open(null);
        drain.look();
        assertFalse(old.isTaken() || hand.isDraining());

        DrainRequestFiles fresh = ask();
        drain.look();
        assertEquals(WorkerDrain.DRAINED, fresh.answer());
    }

    @Test
    void aWorkerThatCouldNotReadTheOldRequestsTakesNone() throws IOException {
        Path late = directory.resolve("TEST-missing/TEST-late");
        drain.requests = new DrainRequests(late);
        drain.open(null);
        Files.createDirectories(late);
        DrainRequestFiles asked = DrainRequestFiles.ask(late);

        drain.look();

        assertFalse(asked.isTaken(), "it may be a question to the last process");
    }

    /** The script reads no configuration, so the two must name the same place. */
    @Test
    void theScriptAndTheWorkerNameTheSameFiles() throws IOException {
        String script = Files.readString(DrainScriptTest.SCRIPT);

        assertTrue(script.contains("\ndir=" + DrainRequests.DIRECTORY.toString().replace('\\', '/') + "\n"));
        assertTrue(script.contains("mktemp -d \"$dir/" + DrainRequests.PREFIX + "XXXXXX\""));
        assertTrue(script.contains("over=\"$dir/" + DrainRequests.WITHDRAWN + "${mine##*/}\""));
        assertTrue(script.contains("touch \"$mine/" + DrainRequests.ASK + "\""));
        assertTrue(script.contains("mv \"$mine/" + DrainRequests.ASK + "\" "));
        assertTrue(script.contains("-e \"$mine/" + DrainRequests.TAKEN + "\""));
        assertTrue(script.contains("cat \"$mine/" + DrainRequests.ANSWER + "\""));
        assertTrue(script.contains("[ \"$answer\" = " + WorkerDrain.DRAINED + " ] && exit 0"));
    }
}
