package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.objectstore.ObjectStoreException;
import dev.codespire.objectstore.StoreFault;
import dev.codespire.runtime.UnitNotStartedException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Which copy of a finished build a reader gets, and what it gets with it. */
class StoredReadsTest extends StoredReadsCase {
    @Test
    void aBuildThatNoStoreConfirmedIsReadFromItsDiskWithoutAQuestion() {
        isConfirmed = false;

        assertEquals(Optional.empty(), read());
        assertEquals(0, arm.asked, "the reader finds a lost disk itself, as before");
        arm.isSilent = true;
        assertEquals(Optional.empty(), read());
    }

    /** A disk on a node that is gone still looks readable, and a pod would wait for it. */
    @Test
    void aStoreThatHasTheBuildIsReadAndTheDiskIsNotLookedAt() {
        assertTrue(read().isPresent());

        assertEquals(0, arm.asked);
    }

    @Test
    void aStoreThatDoesNotHelpLeavesTheDisk() {
        for (StoreAnswer other : List.of(StoreAnswer.NO_ANSWER, StoreAnswer.MISSING)) {
            answer = other;

            assertEquals(Optional.empty(), read(), other.name());
        }
        assertEquals(2, arm.asked);
    }

    /** The worker keeps the disk of such a build, and every reader of the cut object would fail. */
    @Test
    void aCutObjectIsReadOnlyWhenThereIsNoDisk() {
        sizeNow = SIZE - 1;
        assertEquals(Optional.empty(), read());

        arm.isOnDisk = false;
        assertTrue(read().isPresent());
    }

    /** Somebody on the way could have replaced the object, and nobody opened it before the disk goes. */
    @Test
    void overPlainHttpTheDiskComesFirst() {
        host = "http://test-store.example";
        assertEquals(Optional.empty(), read());

        arm.isOnDisk = false;
        assertTrue(read().isPresent());
    }

    /** Then the container itself says whether the object is gone or the store is only silent. */
    @Test
    void withNeitherCopyInSightTheStoreIsRead() {
        for (StoreAnswer other : List.of(StoreAnswer.NO_ANSWER, StoreAnswer.MISSING)) {
            answer = other;
            arm.isSilent = false;
            arm.isOnDisk = false;
            assertTrue(read().isPresent(), other.name());

            arm.isSilent = true;
            assertTrue(read().isPresent(), other.name());
        }
    }

    @Test
    void anArmThatKeepsItsDisksReadsNoStore() {
        arm.canDrop = false;

        assertEquals(Optional.empty(), read());
    }

    // ---- what a reader gets

    @Test
    void aReaderGetsOneLinkAndTheKeyAndTheyAreScrubbedFromTheLog() {
        Map<String, String> environment = read().orElseThrow();

        assertEquals(Set.of("SPIRE_STORE_GET_URL", "SPIRE_STORE_KEY", "SPIRE_STORE_RUN", "SPIRE_STORE_BUDGET_SECONDS"),
                environment.keySet());
        assertEquals(RUN, environment.get("SPIRE_STORE_RUN"));
        String line = LiveSecrets.clean("TEST " + environment.get("SPIRE_STORE_GET_URL") + " " + SIGNATURE + " " + DATA_KEY);
        assertFalse(line.contains(SIGNATURE), line);
        assertFalse(line.contains(DATA_KEY), line);
    }

    @Test
    void eachReaderHasItsOwnTimes() {
        assertEquals("30", read().orElseThrow().get("SPIRE_STORE_BUDGET_SECONDS"), "half of the check's own limit");
        assertEquals(Duration.ofSeconds(360), life);
        assertEquals("600", reads.forCheck(RUN, Duration.ofHours(1)).orElseThrow().get("SPIRE_STORE_BUDGET_SECONDS"));

        assertEquals("120", reads.forPublisher(RUN, Instant.now().plusSeconds(1000)).orElseThrow()
                .get("SPIRE_STORE_BUDGET_SECONDS"));
        assertTrue(life.toSeconds() > 1400 && life.toSeconds() <= 1501, life.toString());
        assertEquals("1", reads.forPublisher(RUN, Instant.EPOCH).orElseThrow().get("SPIRE_STORE_BUDGET_SECONDS"));
        assertEquals(Duration.ofSeconds(501), life, "a permit that is over may still be observed");

        assertEquals("240", reads.started(from(RUN)).init().environment().get("SPIRE_STORE_BUDGET_SECONDS"));
        assertEquals(Duration.ofSeconds(901), life);
    }

    @Test
    void aLinkThatCannotBeMadeNamesNoAddress() {
        for (RuntimeException failure : List.of(new ObjectStoreException(StoreFault.TLS),
                new IllegalStateException("TEST https://test-store.example/TEST?X-Amz-Signature=" + SIGNATURE))) {
            linkFailure = failure;

            UnitNotStartedException refused = assertThrows(UnitNotStartedException.class, this::read);

            assertFalse(refused.detail().contains("example"), refused.detail());
            assertNull(refused.getCause());
        }
        linkFailure = new ObjectStoreException(StoreFault.TLS);
        assertEquals("the build store's link could not be made (tls)",
                assertThrows(UnitNotStartedException.class, this::read).detail());
    }

    /** The link in the text was never registered, so no filter of the log knows it. */
    @Test
    void aLinkThatCannotBeMadeIsNotInTheLog() {
        linkFailure = new IllegalStateException("TEST https://test-store.example/TEST?X-Amz-Signature=" + SIGNATURE);

        String logged = LoggedText.of(StoredReads.class, () -> assertThrows(UnitNotStartedException.class, this::read));

        assertTrue(logged.contains("IllegalStateException"), logged);
        assertFalse(logged.contains(SIGNATURE), logged);
    }
}
