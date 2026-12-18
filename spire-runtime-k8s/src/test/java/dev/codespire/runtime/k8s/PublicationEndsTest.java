package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.PublishEnd;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Only an end that proves no publisher ran may be tried again. */
class PublicationEndsTest {
    private final List<String> lines = new ArrayList<>();

    @Test
    void anEndedPublisherIsFinalAndAddsNoLine() {
        assertTrue(PublicationEnds.of(PublishEnd.ended(), lines::add).salvaged());
        assertEquals(List.of(), lines);
    }

    @Test
    void aPublisherThatNeverStartedMayBeTriedAgain() {
        Finalization end = PublicationEnds.of(PublishEnd.notStarted("TEST-quota"), lines::add);

        assertFalse(end.salvaged());
        assertTrue(end.detail().contains("TEST-quota"), end.detail());
        assertEquals(List.of(), lines);
    }

    @Test
    void anEndNobodyKnowsIsFinalAndNamed() {
        assertTrue(PublicationEnds.of(PublishEnd.unread("TEST-log lost"), lines::add).salvaged());

        assertEquals(1, lines.size());
        assertTrue(lines.getFirst().contains("\"cause\":\"PUBLICATION_UNKNOWN\""), lines.getFirst());
        assertTrue(lines.getFirst().contains("TEST-log lost"), lines.getFirst());
    }

    @Test
    void aCancelledPublicationIsNotFinalHereAndSaysSo() {
        assertFalse(PublicationEnds.cancelled(lines::add).salvaged());
        assertTrue(lines.getFirst().contains("\"cause\":\"PUBLICATION_CANCELLED\""), lines.getFirst());
    }

    @Test
    void lostWorkIsFinalAndNamed() {
        assertTrue(PublicationEnds.handoffLost(HeldPublication.CLAIM_GONE, lines::add).salvaged());
        assertTrue(lines.getFirst().contains("\"cause\":\"HANDOFF_LOST\""), lines.getFirst());
    }

    @Test
    void anEndThatIsNoneOfAPermittedPublicationIsRefused() {
        assertThrows(IllegalStateException.class, () -> PublicationEnds.of(PublishEnd.beside(), lines::add));
        assertThrows(IllegalStateException.class, () -> PublicationEnds.of(PublishEnd.running(), lines::add));
    }

    @Test
    void aLineStaysOneLineOfJsonWhateverTheReasonHolds() {
        String line = PublicationEnds.failedLine("TEST", "a \"quote\", a back\\slash\nand a line");

        assertEquals("{\"event\":\"failed\",\"cause\":\"TEST\",\"detail\":\"a \\\"quote\\\", a back\\\\slash\\u000aand a line\"}",
                line);
    }

    /** The scheduler's words for a claim whose disk is on a node that is gone. */
    @Test
    void onlyAPodThatWasNotPlacedForItsVolumeIsClaimTrouble() {
        assertTrue(PublicationEnds.isClaimTrouble("the publisher of TEST did not start within PT3S; not scheduled: "
                + "Unschedulable 0/3 nodes are available: 3 node(s) had volume node affinity conflict."));
        assertTrue(PublicationEnds.isClaimTrouble("TEST; not scheduled: Unschedulable persistentvolumeclaim "
                + "\"TEST-claim\" not found"));
        assertFalse(PublicationEnds.isClaimTrouble("TEST; not scheduled: Unschedulable 0/3 nodes are available: "
                + "3 Insufficient cpu."));
        assertFalse(PublicationEnds.isClaimTrouble("the seal of a pod with a volume failed"));
    }
}
