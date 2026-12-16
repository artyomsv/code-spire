package dev.codespire.llm;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Round-aware re-review, slice 3: the reply's last line decides its finding and is never posted. */
class FollowUpAnswerTest {

    @Test
    void aWithdrawnLineIsReadAndRemoved() {
        FollowUpAnswer answer = FollowUpAnswer.of("You are right, the guard covers it.\n\nDECISION: withdrawn\n");

        assertEquals("You are right, the guard covers it.", answer.text());
        assertEquals(FollowUpAnswer.Decision.WITHDRAWN, answer.decision());
    }

    @Test
    void aStandsLineIsReadAndRemoved() {
        FollowUpAnswer answer = FollowUpAnswer.of("The null still reaches line 4.\n  decision:  Stands  ");

        assertEquals("The null still reaches line 4.", answer.text());
        assertEquals(FollowUpAnswer.Decision.STANDS, answer.decision());
    }

    /** artyomsv/code-spire#569: "Fixed in <commit>" was answered withdrawn and closed as declined; fixed is its own. */
    @Test
    void aFixedLineIsReadAndRemoved() {
        FollowUpAnswer answer = FollowUpAnswer.of("Confirmed in `d492b56`: the guard is there.\nDECISION: Fixed");

        assertEquals("Confirmed in `d492b56`: the guard is there.", answer.text());
        assertEquals(FollowUpAnswer.Decision.FIXED, answer.decision());
    }

    @Test
    void aDecisionLineNotLastIsText() {
        String raw = "DECISION: withdrawn\nOn second thought, it stands.";

        assertEquals(new FollowUpAnswer(raw, FollowUpAnswer.Decision.NONE), FollowUpAnswer.of(raw));
    }

    @Test
    void aMalformedLineIsText() {
        String raw = "Maybe.\nDECISION: maybe";

        assertEquals(new FollowUpAnswer(raw, FollowUpAnswer.Decision.NONE), FollowUpAnswer.of(raw));
    }

    @Test
    void noLineIsNone() {
        assertEquals(new FollowUpAnswer("Thanks.", FollowUpAnswer.Decision.NONE), FollowUpAnswer.of("  Thanks.  "));
        assertEquals(new FollowUpAnswer("", FollowUpAnswer.Decision.NONE), FollowUpAnswer.of(null));
    }
}
