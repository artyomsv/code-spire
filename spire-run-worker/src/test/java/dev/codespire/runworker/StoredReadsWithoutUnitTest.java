package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.RunUnitSpec;
import java.time.Duration;
import java.time.Instant;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Which copy a reader gets on an arm that removes the whole unit of a stored build. */
class StoredReadsWithoutUnitTest extends StoredReadsCase {
    private PublicationPlaces.Place kept;

    @BeforeEach
    void anArmThatKeepsNoUnit() {
        arm.isUnitKept = false;
        reads.places = new PublicationPlaces() {
            @Override Place once(String runId, Supplier<Place> choice) {
                kept = kept == null ? choice.get() : kept;
                return kept;
            }
        };
    }

    private boolean isPublishedFromStore() {
        return reads.forPublisher(RUN, Instant.now().plusSeconds(60)).isPresent();
    }

    /** The first publisher may have pushed, so a recovery that finds another state of the disk must not change the place. */
    @Test
    void thePlaceOfAPublicationStays() {
        host = "http://test-store.example";
        assertFalse(isPublishedFromStore());
        arm.isOnDisk = false;
        assertFalse(isPublishedFromStore());

        kept = null;
        assertTrue(isPublishedFromStore());
        arm.isOnDisk = true;
        assertTrue(isPublishedFromStore());
    }

    /** With Disk selected nothing is written and nothing is asked. */
    @Test
    void aBuildThatNoStoreConfirmedChoosesNoPlace() {
        isConfirmed = false;

        assertFalse(isPublishedFromStore());

        assertNull(kept);
        assertEquals(0, arm.asked);
    }

    /** A check and a publisher look at the ended containers, and a clone only mounts the volume. */
    @Test
    void aCloneNeedsLessOfTheDiskThanACheck() {
        answer = StoreAnswer.NO_ANSWER;
        arm.isWhole = false;

        assertTrue(read().isPresent());
        assertTrue(isPublishedFromStore());
        RunUnitSpec saved = from(RUN);
        assertSame(saved, reads.started(saved));
    }

    /** Its create may pull an image for minutes, and its clone comes after that. */
    @Test
    void theLinkOfACloneLivesAsLongAsTheArmMayNeedForIt() {
        arm.fetchWindow = Duration.ofSeconds(1800);

        reads.started(from(RUN));

        assertEquals(Duration.ofSeconds(1801), life);
    }
}
