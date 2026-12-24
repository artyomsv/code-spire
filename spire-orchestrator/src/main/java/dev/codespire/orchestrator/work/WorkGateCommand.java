package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkGate;
import dev.codespire.worksource.SlashCommand;

/** The complete ticket command of a decision, in one place: the dashboard, the opening comment and a refusal show it. */
final class WorkGateCommand {
    private WorkGateCommand() {}

    /** Whether a ticket command can answer it: a protected-path refusal is answered on the dashboard only. */
    static boolean answerable(WorkGate gate) {
        return gate != null && "OPEN".equals(gate.state()) && gate.refusal() == null;
    }

    static String line(WorkGate gate, String word) {
        return "/" + word + " " + gate.id() + " " + gate.generation() + " " + (gate.artifact() == null ? "-" : gate.artifact());
    }

    /** What a comment that opens a decision ends with; empty when no decision a ticket can answer is open. */
    static String invitation(WorkGate gate, UntrustedText.Markup markup) {
        if (!answerable(gate)) return "";
        return "\n\nTo answer on this ticket, an allowed person posts one of these commands as the whole comment.\n\nApprove:\n\n"
                + block(line(gate, SlashCommand.APPROVE), markup) + "\n\nReject:\n\n" + block(line(gate, SlashCommand.REJECT), markup)
                + "\n\nThe word /approve or /reject alone also works while this is the only open decision.";
    }

    /** A block to copy from. In Markdown a fence of exactly three backticks, inside which GitLab runs no quick action. */
    static String block(String line, UntrustedText.Markup markup) {
        String fence = markup == UntrustedText.Markup.WIKI ? "{noformat}" : "```";
        return fence + "\n" + line + "\n" + fence;
    }
}
