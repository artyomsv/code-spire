package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Which question goes to a build store, and how often. */
class StoredBuildsTest {
    private static final String RUN = "TEST-run";

    private boolean isStored = true;
    private boolean isNamed = true;
    private final Deque<StoreAnswer> answers = new ArrayDeque<>();
    private int asked;
    private final StoredBuilds stored = new StoredBuilds();

    @BeforeEach
    void wire() {
        stored.pause = Duration.ZERO;
        stored.objects = new HeldObjects() {
            @Override Optional<HeldObject> find(String runId) {
                return isNamed ? Optional.of(new HeldObject(runId, FakeStoredBuilds.STORE, "TEST-object", "TEST-key", isStored))
                        : Optional.empty();
            }
        };
        stored.calls = new BuildStoreCalls() {
            @Override StoreAnswer ask(UUID storeId, String name) {
                asked++;
                return answers.removeFirst();
            }
        };
    }

    @Test
    void aBuildWithoutAnObjectIsOnTheDisk() {
        isNamed = false;

        assertEquals(StoreAnswer.ON_DISK, stored.ask(RUN));
        assertEquals(0, asked);
    }

    /** The claim named an object, and the upload never happened. The store would say "missing", and the disk has the build. */
    @Test
    void anObjectThatWasNeverConfirmedIsNotAskedFor() {
        isStored = false;

        assertEquals(StoreAnswer.ON_DISK, stored.ask(RUN));
        assertEquals(0, asked);
    }

    @Test
    void aStoreThatGivesNoAnswerIsAskedThreeTimes() {
        answers.addAll(List.of(StoreAnswer.NO_ANSWER, StoreAnswer.NO_ANSWER, StoreAnswer.NO_ANSWER, StoreAnswer.THERE));

        assertEquals(StoreAnswer.NO_ANSWER, stored.askAgain(RUN));
        assertEquals(3, asked);
    }

    @Test
    void theFirstAnswerCounts() {
        answers.addAll(List.of(StoreAnswer.NO_ANSWER, StoreAnswer.MISSING, StoreAnswer.THERE));

        assertEquals(StoreAnswer.MISSING, stored.askAgain(RUN));
        assertEquals(2, asked);
    }
}
