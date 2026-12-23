package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.objectstore.ObjectStoreException;
import dev.codespire.objectstore.StoreFault;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Which question goes to a build store, and how often. */
class StoredBuildsTest {
    private static final String RUN = "TEST-run";

    private boolean isConfirmed = true;
    private final Deque<StoreAnswer> answers = new ArrayDeque<>();
    private int asked;
    private OptionalLong size = OptionalLong.of(4096);
    private RuntimeException sizeFailure;
    private final StoredBuilds stored = new StoredBuilds();

    @BeforeEach
    void wire() {
        stored.pause = Duration.ZERO;
        stored.objects = new HeldObjects() {
            @Override Optional<HeldObject.Place> confirmed(String runId) {
                return isConfirmed ? Optional.of(new HeldObject.Place(FakeStoredBuilds.STORE, "TEST-object")) : Optional.empty();
            }

            @Override OptionalLong storedBytes(String runId) {
                return OptionalLong.of(4096);
            }
        };
        stored.calls = new BuildStoreCalls() {
            @Override StoreAnswer ask(UUID storeId, String name) {
                asked++;
                return answers.removeFirst();
            }

            @Override OptionalLong size(UUID storeId, String name) {
                asked++;
                if (sizeFailure != null) {
                    throw sizeFailure;
                }
                return size;
            }
        };
    }

    /** The claim named an object, and the upload never happened. The store would say "missing", and the disk has the build. */
    @Test
    void anObjectThatWasNeverConfirmedIsNotAskedFor() {
        isConfirmed = false;

        assertEquals(StoreAnswer.ON_DISK, stored.ask(RUN));
        assertEquals(0, asked);
    }

    /** The last other copy goes on this answer, so a part of the object is not enough. */
    @Test
    void onlyAnObjectOfTheSameSizeIsWhole() {
        assertTrue(stored.isWhole(RUN));
        for (OptionalLong other : List.of(OptionalLong.of(4095), OptionalLong.of(0), OptionalLong.empty())) {
            size = other;
            assertFalse(stored.isWhole(RUN), other.toString());
        }
        size = OptionalLong.of(4096);
        sizeFailure = new ObjectStoreException(StoreFault.UNREACHABLE);
        assertFalse(stored.isWhole(RUN));
    }

    @Test
    void anObjectThatWasNeverConfirmedIsNotWhole() {
        isConfirmed = false;

        assertFalse(stored.isWhole(RUN));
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
