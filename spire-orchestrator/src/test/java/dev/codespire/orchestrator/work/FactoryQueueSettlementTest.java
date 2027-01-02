package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.orchestrator.work.FactoryOrder.Kind;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FactoryQueueSettlementTest extends FactoryQueuePassFixture {

    /** The rows behind it would go out of order, also when a slot becomes free a moment later. */
    @Test
    void aClaimThatFindsNoSlotEndsTheSending() {
        capacity = 3;
        UUID first = waits(Kind.CONTINUATION, A, 9);
        waits(Kind.FIRST_BUILD, B, 8);
        UUID check = waits(Kind.CHECK, B, 1);
        UUID later = waits(Kind.CHECK, B, 0);
        withoutSlot.addAll(List.of(first, check));

        pass();

        assertEquals(List.of(check), tried);
        assertEquals(List.of(later), settled);
    }

    /** A build and a draft would ask a forge for nothing. A check is only refused or answered, never sent out of order. */
    @Test
    void withNoSlotNothingIsSentAndTheChecksAreSettled() {
        capacity = 0;
        waits(Kind.CONTINUATION, A, 9);
        waits(Kind.FIRST_BUILD, A, 9);
        waits(Kind.DRAFT, A, 121);
        UUID check = waits(Kind.CHECK, A, 1);
        UUID other = waits(Kind.CHECK, B, 0);
        failing.add(check);

        pass();

        assertEquals(List.of(), tried);
        assertEquals(Set.of(check, other), Set.copyOf(settled), "one that fails does not hold back the other");
    }

    @Test
    void aCheckWithoutCommandsIsAnsweredWithNoSlotFree() {
        capacity = 0;
        UUID check = new UUID(2, 1);
        withoutCommands.add(check);

        pass();

        assertEquals(List.of(), tried);
        assertEquals(List.of(check), settled);
    }
}
