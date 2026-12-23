package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.runtime.PublishEnd;
import dev.codespire.runtime.RuntimeCallFailedException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** Which log of a gate is used, and that only one is. */
class GateCopyTest {
    private static final String CHECKPOINT = "{\"event\":\"checkpoint\",\"head\":\"TEST\"}\n";
    private static final String DONE = "{\"event\":\"gate_done\",\"head\":\"TEST\"}\n";
    private static final String STORED = "{\"event\":\"stored\",\"bytes\":1}\n";

    private final Deque<Supplier<Optional<String>>> reads = new ArrayDeque<>();
    private final GateCopy copy = new GateCopy(() -> reads.removeFirst().get(), Duration.ZERO);
    private final List<String> lines = new ArrayList<>();

    private void looksAt(String log) {
        reads.add(() -> Optional.of(log));
        copy.look();
    }

    private List<String> handedOver() {
        assertEquals(PublishEnd.unread("TEST gone"), copy.unread("TEST gone", lines::add));
        return lines;
    }

    @Test
    void theFirstLogOfAGateThatIsDoneIsKeptAndNoOtherIsRead() {
        looksAt(CHECKPOINT);
        looksAt(CHECKPOINT + DONE);
        copy.look();

        assertEquals((CHECKPOINT + DONE).lines().toList(), handedOver());
    }

    /** It may not have reached the last bundle. */
    @Test
    void aGateThatWasNotDoneHandsNothingOver() {
        looksAt(CHECKPOINT);
        looksAt(CHECKPOINT + DONE.substring(0, DONE.length() - 4));

        assertEquals(List.of(), handedOver());
    }

    /** Agent text is inside a JSON string there, where its quotes are escaped. */
    @Test
    void aSummaryThatQuotesTheLineIsNotTheLine() {
        looksAt("{\"event\":\"step_summary\",\"json\":\"{\\\"event\\\":\\\"gate_done\\\"}\"}\n");

        assertEquals(List.of(), handedOver());
    }

    @Test
    void aReadThatFailsIsTriedAgain() {
        reads.add(() -> {
            throw new RuntimeCallFailedException("TEST broken");
        });
        copy.look();
        reads.add(() -> {
            throw new CutLogException("TEST cut");
        });
        copy.look();
        reads.add(Optional::empty);
        copy.look();
        looksAt(DONE);

        assertEquals(DONE.lines().toList(), handedOver());
    }

    @Test
    void theLogAtTheEndIsUsedWhenItHasTheAnswer() {
        looksAt(CHECKPOINT + DONE);

        assertEquals(CHECKPOINT + DONE + STORED, copy.orThis(CHECKPOINT + DONE + STORED));
    }

    /** A log that is full begins anew, and a gate that was killed did not write its answer again. */
    @Test
    void theCopyIsUsedWhenTheLogBeganAnew() {
        assertEquals(STORED, copy.orThis(STORED), "there is no copy");
        looksAt(CHECKPOINT + DONE);

        assertEquals(CHECKPOINT + DONE, copy.orThis(STORED));
    }
}
