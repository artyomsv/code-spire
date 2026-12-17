package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.FailedAgent;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.worker.pipeline.FindingMerge.AgentAnswer;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The merged review's agent notes print under their own heading, not under "Rule files" (seen live 2026-12-17 on
 * artyomsv/spire-test#120: the "Agents: …" line sat under a "Rule files:" heading with no rule file named).
 */
class PartialReviewNoteAgentsTest {

    private static final String RULE_NOTE = "`.codespire.d/TEST.md` was not read: TEST.";

    private static AgentAnswer answer(String agent, List<String> ruleNotes) {
        return new AgentAnswer(agent, new ReviewResult(List.of(), "TEST summary", ModelUsage.of("TEST-model", 1, 1))
                .withRuleNotes(ruleNotes));
    }

    @Test
    void agentNotesAloneHaveNoRuleFilesHeading() {
        ReviewResult merged = FindingMerge.merge(List.of(answer("security", List.of())), List.of());

        String note = PartialReviewNote.markdown(merged);

        assertEquals("> **Agents:**\n>\n> - `security` 0.\n\n", note);
        assertFalse(note.contains("Rule files"), note);
    }

    @Test
    void ruleFilesAndAgentsEachHaveTheirOwnHeading() {
        ReviewResult merged = FindingMerge.merge(List.of(answer("security", List.of(RULE_NOTE))),
                List.of(new FailedAgent("tests", "TEST reason")));

        String note = PartialReviewNote.markdown(merged);

        assertTrue(note.endsWith("> **Rule files:**\n>\n> - " + RULE_NOTE + "\n\n"
                + "> **Agents:**\n>\n> - `security` 0.\n> - Agent `tests` did not finish: TEST reason.\n\n"), note);
    }
}
