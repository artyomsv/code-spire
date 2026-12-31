package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.worksource.SlashCommand;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

/** The words the factory puts on a ticket about a command, per tracker markup. */
class WorkCommandRepliesTest {
    private static final UUID GATE = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final String DIGEST = "a".repeat(64);
    private static final String VALUES = " " + GATE + " 3 " + DIGEST;
    private static final Instant NOW = Instant.EPOCH.plusSeconds(60), DEADLINE = Instant.EPOCH.plusSeconds(3600);

    private static WorkGate gate(String state) {
        return gate(state, "plan");
    }

    private static WorkGate gate(String state, String phase) {
        return new WorkGate(GATE, 1, state, phase, 3, 9, 1, null, DIGEST, Instant.EPOCH, DEADLINE, null, null, null, null);
    }

    private static WorkInvitation invitation(WorkGate gate, UntrustedText.Markup markup) {
        return WorkGateCommand.invitation(gate, markup, NOW);
    }

    /** The reply as the ticket shows it while the decision still stands. */
    private static String reply(String word, String reason, WorkGate gate) {
        return reply(new WorkCommandReplies.Refusal("TEST-item", "tracker", "TEST-1", word, reason, "70001"), gate, NOW);
    }

    private static String reply(WorkCommandReplies.Refusal refusal, WorkGate gate, Instant now) {
        WorkSourceEffects.Intent said = WorkCommandReplies.reply(refusal, gate, new WorkCommandReplies.Reader(UntrustedText.Markup.MARKDOWN, now));
        return said.value() + (said.invitation() == null ? "" : said.invitation().text());
    }

    @Test
    void theOpeningCommentHoldsBothCompleteCommands() {
        WorkInvitation markdown = invitation(gate("OPEN"), UntrustedText.Markup.MARKDOWN);
        assertTrue(markdown.text().contains("```\n/approve" + VALUES + "\n```"), markdown.text());
        assertTrue(markdown.text().contains("```\n/reject" + VALUES + "\n```"), markdown.text());
        assertEquals(GATE, markdown.gateId());
        assertEquals(1, markdown.version());

        String wiki = invitation(gate("OPEN"), UntrustedText.Markup.WIKI).text();
        assertTrue(wiki.contains("{noformat}\n/approve" + VALUES + "\n{noformat}"), wiki);
        assertFalse(wiki.contains("```"), wiki);
    }

    @Test
    void aCommentThatOpensNoTicketDecisionHasNoCommand() {
        assertNull(invitation(null, UntrustedText.Markup.MARKDOWN));
        assertNull(invitation(gate("APPROVED"), UntrustedText.Markup.MARKDOWN));
        WorkGate refusal = new WorkGate(GATE, 1, "OPEN", "build", 3, 9, 1, null, DIGEST, Instant.EPOCH, null, null, null, null, null,
                new WorkGate.Refusal(UUID.randomUUID(), "TEST-run", 1, List.of(new RunResult.BlockedChange("TEST-path", "TEST-rule"))));
        assertNull(invitation(refusal, UntrustedText.Markup.MARKDOWN));
    }

    /** The expiry sweep has not run yet, so the decision still says OPEN. */
    @Test
    void aDecisionAtItsDeadlineHasNoCommand() {
        assertTrue(WorkGateCommand.answerable(gate("OPEN"), DEADLINE.minusMillis(1)));
        assertFalse(WorkGateCommand.answerable(gate("OPEN"), DEADLINE));
        WorkCommandReplies.Refusal late = new WorkCommandReplies.Refusal("TEST-item", "tracker", "TEST-1", "approve", "gate_expired", "70001");
        assertFalse(reply(late, gate("OPEN"), DEADLINE).contains(GATE.toString()));
    }

    @Test
    void aReplyGivesTheCommandThePersonTypedWhileTheDecisionIsOpen() {
        String text = reply("reject", "command_incomplete", gate("OPEN"));
        assertTrue(text.contains("/reject" + VALUES), text);
        assertFalse(text.contains("/approve" + VALUES), text);
        assertFalse(reply("approve", "gate_changed", gate("APPROVED")).contains(GATE.toString()));
    }

    /** The word answers nothing, so the reply gives both words that do. */
    @ParameterizedTest
    @ValueSource(strings = {"fix", "review", "finding"})
    void aWordThatAnswersNothingGetsBothCommands(String word) {
        String text = reply(word, "command_not_for_ticket", gate("OPEN"));
        assertTrue(text.contains("/approve" + VALUES), text);
        assertTrue(text.contains("/reject" + VALUES), text);
        assertFalse(reply(word, "command_not_for_ticket", null).contains("/approve"));
    }

    /** Approving again can only fail the same way: the commits that the step continues from are gone. */
    @Test
    void aLostStepOffersOnlyTheRejection() {
        String text = reply("approve", "step_checkpoint_lost", gate("OPEN"));
        assertTrue(text.contains("the step cannot run again"), text);
        assertTrue(text.contains("/reject" + VALUES), text);
        assertFalse(text.contains("/approve" + VALUES), text);
    }

    @Test
    void aShortLandApprovalGetsTheCompleteCommand() {
        String text = reply("approve", "land_command_must_name", gate("OPEN", "land"));
        assertTrue(text.contains("complete command to identify the current land decision and commit"), text);
        assertTrue(text.contains("/approve" + VALUES), text);
    }

    @Test
    void aMergeWithoutAProofSaysWhatIsMissing() {
        String text = reply("approve", "land_checks_required", gate("OPEN", "land"));
        assertTrue(text.contains("at least one must have succeeded"), text);
        assertTrue(text.contains("merge the pull request by hand"), text);
        assertFalse(text.contains("land_checks_required"), text);
    }

    /** The short form may be refused for a decision to merge, so no reply may promise it. */
    @Test
    void theShortFormIsNotOfferedForALand() {
        assertTrue(invitation(gate("OPEN"), UntrustedText.Markup.MARKDOWN).text().contains("alone also works"));
        assertFalse(invitation(gate("OPEN", "land"), UntrustedText.Markup.MARKDOWN).text().contains("alone also works"));
    }

    /** The decision is still open, so the same command works when the store answers. */
    @Test
    void aSilentBuildStoreAsksForTheSameCommandAgain() {
        String text = reply("approve", "build_store_silent", gate("OPEN"));
        assertTrue(text.contains("Comment again when the store answers"), text);
        assertTrue(text.contains("/approve" + VALUES), text);
    }

    /** A line of the reply that starts with a slash would be a command to GitLab, and to the factory. */
    @Test
    void noReplyIsItselfACommand() {
        String open = reply("fix", "command_not_for_ticket", gate("OPEN"));
        assertNull(SlashCommand.word(open));
        assertEquals(2, fencedCommands(open), "both commands are inside a fence");
        assertEquals(1, fencedCommands(reply("approve", "command_incomplete", gate("OPEN"))));
        assertEquals(0, fencedCommands(reply("approve", "no_open_decision", null)));
    }

    /** Counts the command lines, and fails on one outside a fence of exactly three backticks. */
    private static int fencedCommands(String text) {
        boolean fenced = false;
        int commands = 0;
        for (String line : text.split("\n")) {
            if (line.startsWith("`")) {
                assertEquals("```", line, text);
                fenced = !fenced;
            } else if (line.startsWith("/")) {
                assertTrue(fenced, line);
                commands++;
            }
        }
        assertFalse(fenced, "every fence is closed: " + text);
        return commands;
    }

    @Test
    void anUnnamedReasonIsStillGiven() {
        assertTrue(reply("approve", "TEST-new-reason", null).contains("TEST-new-reason"));
    }
}
