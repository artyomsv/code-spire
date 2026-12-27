package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkGate;
import dev.codespire.worksource.SlashCommand;
import java.time.Instant;

/** The complete ticket command of a decision, in one place: the dashboard, the opening comment and a refusal show it. */
final class WorkGateCommand {
    private WorkGateCommand() {}

    /**
     * Whether a ticket command can answer it at this moment: a protected-path refusal is answered on the dashboard only,
     * and a decision past its deadline stays OPEN until the expiry sweep reaches it, while every answer is refused.
     */
    static boolean answerable(WorkGate gate, Instant now) {
        return gate != null && "OPEN".equals(gate.state()) && gate.refusal() == null
                && (gate.expiresAt() == null || gate.expiresAt().isAfter(now));
    }

    static String line(WorkGate gate, String word) {
        return "/" + word + " " + gate.id() + " " + gate.generation() + " " + (gate.artifact() == null ? "-" : gate.artifact());
    }

    /** Both commands, for a comment that opens a decision; null when no decision a ticket can answer is open. */
    static WorkInvitation invitation(WorkGate gate, UntrustedText.Markup markup, Instant now) {
        if (!answerable(gate, now)) return null;
        String text = "\n\nTo answer on this ticket, an allowed person posts one of these commands as the whole comment.\n\nApprove:\n\n"
                + block(line(gate, SlashCommand.APPROVE), markup) + "\n\nReject:\n\n" + block(line(gate, SlashCommand.REJECT), markup)
                + shortForm(gate);
        return new WorkInvitation(gate.id(), gate.version(), text);
    }

    /** A decision to merge may need the complete command ({@link WorkTicketCommands#LAND_MUST_NAME}), so it is not promised there. */
    private static String shortForm(WorkGate gate) {
        if ("land".equals(gate.phase())) return "";
        return "\n\nThe word /approve or /reject alone also works while this is the only open decision, from "
                + WorkTicketCommands.CLOCK_ALLOWANCE.toSeconds() + " seconds after it opened.";
    }

    /** One command, for a person who typed that word. The caller has checked {@link #answerable}. */
    static WorkInvitation invitation(WorkGate gate, String word, UntrustedText.Markup markup) {
        return new WorkInvitation(gate.id(), gate.version(), "\n\nTo " + word
                + " the decision that is open now, post this as the whole comment on this ticket:\n\n" + block(line(gate, word), markup));
    }

    /** A block to copy from. In Markdown a fence of exactly three backticks, inside which GitLab runs no quick action. */
    private static String block(String line, UntrustedText.Markup markup) {
        String fence = markup == UntrustedText.Markup.WIKI ? "{noformat}" : "```";
        return fence + "\n" + line + "\n" + fence;
    }
}
