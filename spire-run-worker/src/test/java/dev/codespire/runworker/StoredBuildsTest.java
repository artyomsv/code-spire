package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.objectstore.ObjectStoreException;
import dev.codespire.objectstore.SignedLink;
import dev.codespire.objectstore.StoreAddressCheck;
import dev.codespire.objectstore.StoreFault;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Arrays;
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
    private OptionalLong recorded = OptionalLong.of(4096);
    private boolean isPlain;
    private boolean isLinkOver;
    private Duration askedAge;
    private boolean isWhatTheGateSent = true;
    private RuntimeException readFailure;
    private int read;
    private String[] storeAddresses = {"10.0.0.5"};
    private final StoredBuilds stored = new StoredBuilds();

    @BeforeEach
    void wire() {
        stored.pause = Duration.ZERO;
        stored.addresses = new StoreAddressCheck(this::lookup);
        stored.objects = new HeldObjects() {
            @Override Optional<HeldObject.Place> confirmed(String runId) {
                return isConfirmed ? Optional.of(new HeldObject.Place(FakeStoredBuilds.STORE, "TEST-object")) : Optional.empty();
            }

            @Override OptionalLong storedBytes(String runId) {
                return recorded;
            }

            @Override boolean wasStoredBefore(String runId, Duration age) {
                askedAge = age;
                return isLinkOver;
            }

            @Override Optional<HeldObject> find(String runId) {
                return Optional.of(new HeldObject(runId, FakeStoredBuilds.STORE, "TEST-object", "TEST-data-key"));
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

            @Override boolean isPlain(UUID storeId) {
                return isPlain;
            }

            @Override SignedLink readLink(UUID storeId, String name, Duration life) {
                String scheme = isPlain ? "http" : "https";
                return new SignedLink(URI.create(scheme + "://test-store.example/TEST/" + name), Instant.now().plus(life));
            }

            @Override boolean opens(HeldObject object) {
                assertEquals(RUN, object.runId());
                read++;
                if (readFailure != null) {
                    throw readFailure;
                }
                return isWhatTheGateSent;
            }
        };
    }

    private InetAddress[] lookup(String host) throws UnknownHostException {
        if (storeAddresses.length == 0) {
            throw new UnknownHostException(host);
        }
        return Arrays.stream(storeAddresses).map(InetAddress::ofLiteral).toArray(InetAddress[]::new);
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

    /** A reader takes the disk then. Who answers for the build must know that nobody was asked. */
    @Test
    void aFailedDatabaseIsNoSilentStore() {
        sizeFailure = new BuildStores.Unread(new java.sql.SQLException("TEST refused"));
        assertFalse(stored.isWhole(RUN));
        assertThrows(BuildStores.Unread.class, () -> stored.isSaidWhole("TEST-next", null, RUN));

        sizeFailure = new ObjectStoreException(StoreFault.UNREACHABLE);
        assertFalse(stored.isSaidWhole("TEST-next", null, RUN));
    }

    @Test
    void anObjectThatWasNeverConfirmedIsNotWhole() {
        isConfirmed = false;

        assertFalse(stored.isWhole(RUN));
        assertEquals(0, asked);
    }

    /** With TLS nobody saw the link, so the size is enough and nothing is downloaded. */
    @Test
    void anEncryptedStoreReplacesTheDiskAtOnce() {
        assertTrue(stored.mayReplaceTheDisk(RUN, Duration.ZERO));
        assertEquals(0, read);

        size = OptionalLong.of(4095);
        assertFalse(stored.mayReplaceTheDisk(RUN, Duration.ZERO));
        isConfirmed = false;
        assertFalse(stored.mayReplaceTheDisk(RUN, Duration.ZERO));
    }

    /** Whoever saw the link can still write, so what the store has now proves nothing. It is not asked. */
    @Test
    void aPlainStoreDoesNotReplaceTheDiskWhileALinkCanWrite() {
        isPlain = true;

        assertFalse(stored.mayReplaceTheDisk(RUN, Duration.ofMinutes(10)));

        assertEquals(0, asked);
        assertEquals(0, read);
        assertEquals(Duration.ofMinutes(45), askedAge, "the longest link lives 30 minutes, and the clocks differ");
        stored.mayReplaceTheDisk(RUN, Duration.ofHours(1));
        assertEquals(Duration.ofMinutes(75), askedAge, "a gate may have had a link for longer");
    }

    @Test
    void aPlainStoreReplacesTheDiskOnceTheObjectOpened() {
        isPlain = true;
        isLinkOver = true;

        assertTrue(stored.mayReplaceTheDisk(RUN, Duration.ZERO));
        assertEquals(1, read);
    }

    /** The size is right in both. */
    @Test
    void anObjectOfAPlainStoreThatDoesNotOpenLeavesTheDisk() {
        isPlain = true;
        isLinkOver = true;
        isWhatTheGateSent = false;
        assertFalse(stored.mayReplaceTheDisk(RUN, Duration.ZERO));

        isWhatTheGateSent = true;
        readFailure = new ObjectStoreException(StoreFault.UNREACHABLE);
        assertFalse(stored.mayReplaceTheDisk(RUN, Duration.ZERO));
        assertEquals(2, read);
    }

    @Test
    void aPlainStoreWithAnObjectOfAnotherSizeIsNotRead() {
        isPlain = true;
        isLinkOver = true;
        size = OptionalLong.of(4095);

        assertFalse(stored.mayReplaceTheDisk(RUN, Duration.ZERO));
        assertEquals(0, read);
    }

    /** The worker reaches such a store and a build that starts from this one would not. Without the disk it could not start. */
    @Test
    void aPlainStoreThatNoCloneCanReachLeavesTheDisk() {
        isPlain = true;
        isLinkOver = true;
        for (String[] found : List.of(new String[] {"fd00::1"}, new String[0])) {
            storeAddresses = found;

            String logged = LoggedText.of(StoredBuilds.class,
                    () -> assertFalse(stored.mayReplaceTheDisk(RUN, Duration.ZERO), Arrays.toString(found)));

            assertTrue(logged.contains(found.length == 0 ? "unreachable" : "address_refused"), logged);
            assertFalse(logged.contains("test-store.example") || logged.contains("fd00"), logged);
        }
        assertEquals(0, read, "a whole object is not read for a disk that stays anyway");

        storeAddresses = new String[] {"fd00::1", "10.0.0.5"};
        assertTrue(stored.mayReplaceTheDisk(RUN, Duration.ZERO));
    }

    /** With TLS the proxy of the clone looks the name up itself. */
    @Test
    void anEncryptedStoreNeedsNoAddressForAClone() {
        storeAddresses = new String[] {"fd00::1"};

        assertTrue(stored.mayReplaceTheDisk(RUN, Duration.ZERO));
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

    @Test
    void theTextOfAFailureIsNotLogged() {
        sizeFailure = new IllegalStateException("TEST https://test-store.example/TEST");

        String logged = LoggedText.of(StoredBuilds.class, () -> assertFalse(stored.isWhole(RUN)));

        assertTrue(logged.contains("IllegalStateException"), logged);
        assertFalse(logged.contains("test-store.example"), logged);
    }

    /** Two unknown sizes are the same, and that proves nothing. */
    @Test
    void aBuildWithoutARecordedSizeIsNotWhole() {
        recorded = OptionalLong.empty();
        assertFalse(stored.isWhole(RUN));

        size = OptionalLong.empty();
        assertFalse(stored.isWhole(RUN), "neither has a size, because there is no object");
    }

    @Test
    void theTextOfAReadThatFailedIsNotLogged() {
        isPlain = true;
        isLinkOver = true;
        readFailure = new IllegalStateException("TEST http://test-store.example/TEST");

        String logged = LoggedText.of(StoredBuilds.class, () -> assertFalse(stored.mayReplaceTheDisk(RUN, Duration.ZERO)));

        assertTrue(logged.contains("IllegalStateException"), logged);
        assertFalse(logged.contains("test-store.example"), logged);
    }
}
