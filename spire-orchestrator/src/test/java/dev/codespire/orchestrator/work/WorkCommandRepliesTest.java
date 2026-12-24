package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkGate;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The words the factory puts on a ticket about a command, per tracker markup. */
class WorkCommandRepliesTest {
    private static final UUID GATE = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final String DIGEST = "a".repeat(64);
    private static final String VALUES = " " + GATE + " 3 " + DIGEST;

    private static WorkGate gate(String state) {
        return new WorkGate(GATE, 1, state, "plan", 3, 9, 1, null, DIGEST, Instant.EPOCH, Instant.EPOCH, null, null, null, null);
    }

    private static String reply(String word, String reason, WorkGate gate) {
        return WorkCommandReplies.text(new WorkCommandReplies.Refusal("TEST-item", "tracker", "TEST-1", word, reason), gate,
                UntrustedText.Markup.MARKDOWN);
    }

    @Test
    void theOpeningCommentHoldsBothCompleteCommands() {
        String markdown = WorkGateCommand.invitation(gate("OPEN"), UntrustedText.Markup.MARKDOWN);
        assertTrue(markdown.contains("```\n/approve" + VALUES + "\n```"), markdown);
        assertTrue(markdown.contains("```\n/reject" + VALUES + "\n```"), markdown);

        String wiki = WorkGateCommand.invitation(gate("OPEN"), UntrustedText.Markup.WIKI);
        assertTrue(wiki.contains("{noformat}\n/approve" + VALUES + "\n{noformat}"), wiki);
        assertFalse(wiki.contains("```"), wiki);
    }

    @Test
    void aCommentThatOpensNoTicketDecisionHasNoCommand() {
        assertEquals("", WorkGateCommand.invitation(null, UntrustedText.Markup.MARKDOWN));
        assertEquals("", WorkGateCommand.invitation(gate("APPROVED"), UntrustedText.Markup.MARKDOWN));
        WorkGate refusal = new WorkGate(GATE, 1, "OPEN", "build", 3, 9, 1, null, DIGEST, Instant.EPOCH, null, null, null, null, null,
                new WorkGate.Refusal(UUID.randomUUID(), "TEST-run", 1, java.util.List.of(new RunResult.BlockedChange("TEST-path", "TEST-rule"))));
        assertEquals("", WorkGateCommand.invitation(refusal, UntrustedText.Markup.MARKDOWN));
    }

    @Test
    void aReplyGivesTheCommandThePersonTypedWhileTheDecisionIsOpen() {
        String text = reply("reject", "command_incomplete", gate("OPEN"));
        assertTrue(text.contains("/reject" + VALUES), text);
        assertFalse(text.contains("/approve" + VALUES), text);
        assertFalse(reply("approve", "gate_changed", gate("APPROVED")).contains(GATE.toString()));
        assertFalse(reply("fix", "command_not_for_ticket", gate("OPEN")).contains(GATE.toString()));
    }

    /** A line of the reply that starts with a slash would be a command to GitLab, and to the factory. */
    @Test
    void noReplyIsItselfACommand() {
        assertNull(dev.codespire.worksource.SlashCommand.word(reply("approve", "command_incomplete", gate("OPEN"))));
        for (String line : reply("approve", "no_open_decision", null).split("\n")) assertFalse(line.startsWith("/"), line);
    }

    @Test
    void anUnnamedReasonIsStillGiven() {
        assertTrue(reply("approve", "TEST-new-reason", null).contains("TEST-new-reason"));
    }
}
