package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.orchestrator.work.FactoryOrder.Kind;
import dev.codespire.orchestrator.work.FactoryOrder.Pending;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** When the screens are told, with a fake queue and a fake send. */
class FactoryQueueNoticesTest {

    private static final UUID A = new UUID(0, 1);
    private static final Pending CHECK = new Pending(Kind.CHECK, new UUID(1, 1), "TEST-check", A, Instant.EPOCH);
    private static final Pending OTHER = new Pending(Kind.CHECK, new UUID(1, 2), "TEST-other", A, Instant.EPOCH);

    private int sent;
    private boolean isSendBroken;
    private boolean isReadBroken;
    /** What the read at the end of a pass finds. */
    private FactorySlots.Usage usage = oneSlot(1);
    private List<Pending> pending = List.of();

    private final FactoryQueueNotices notices = new FactoryQueueNotices() {
        @Override
        void send() {
            if (isSendBroken) {
                throw new IllegalStateException("TEST broken send");
            }
            sent++;
        }
    };

    /** One run worker with one slot. */
    private static FactorySlots.Usage oneSlot(int inUse) {
        return new FactorySlots.Usage(true, 1, inUse, Map.of(A, inUse), Instant.EPOCH);
    }

    private static FactorySlots.Usage noWorkerKnown(int inUse) {
        return new FactorySlots.Usage(false, 0, inUse, Map.of(A, inUse), Instant.EPOCH);
    }

    @BeforeEach
    void aFirstPassWasTold() {
        notices.view = new FactoryQueueView() {
            @Override
            public Found find() {
                if (isReadBroken) {
                    throw new IllegalStateException("TEST broken read");
                }
                return new Found(usage, pending);
            }
        };
        pass();
        assertEquals(1, sent, "a restart may have missed a change, so the first pass tells");
        sent = 0;
    }

    /** A pass that finds what is there and sends nothing. */
    private void pass() {
        notices.found(usage, pending);
        notices.tell();
    }

    @Test
    void aPassThatChangesNothingTellsNobody() {
        pass();
        pass();

        assertEquals(0, sent);
    }

    @Test
    void aChangeIsToldOnce() {
        usage = oneSlot(0);

        pass();
        pass();

        assertEquals(1, sent);
    }

    /** The numbers stay the same and the line does not. */
    @Test
    void aNewOrderIsAChange() {
        pending = List.of(CHECK);
        pass();
        sent = 0;
        pending = List.of(OTHER);

        pass();

        assertEquals(1, sent);
    }

    /** A build ended and its check took the slot: the pass leaves the numbers of the last one, and a screen saw others. */
    @Test
    void whatThePassFoundCountsAlsoWhenItLeavesTheOldNumbers() {
        notices.found(oneSlot(0), List.of(CHECK));

        notices.tell();

        assertEquals(1, sent);
    }

    @Test
    void withNoWorkerKnownTheNumbersAreNoChange() {
        usage = noWorkerKnown(1);
        pass();
        sent = 0;
        usage = noWorkerKnown(5);
        pending = List.of(CHECK);

        pass();

        assertEquals(0, sent, "the screens show nothing of the queue then");
    }

    @Test
    void aNoticeThatFailedIsSentByTheNextPass() {
        usage = oneSlot(0);
        isSendBroken = true;
        assertDoesNotThrow(this::pass);
        isSendBroken = false;

        pass();
        pass();

        assertEquals(1, sent);
    }

    /** The change was seen before the read broke, and it is not forgotten. */
    @Test
    void aReadThatFailsStopsNobodyAndLosesNoChange() {
        isReadBroken = true;
        notices.found(oneSlot(0), List.of());
        assertDoesNotThrow(notices::tell);
        isReadBroken = false;

        pass();

        assertEquals(1, sent);
    }

    @Test
    void aQueueThatCannotBeComparedStopsNobody() {
        assertDoesNotThrow(() -> notices.found(null, List.of()));
    }
}
