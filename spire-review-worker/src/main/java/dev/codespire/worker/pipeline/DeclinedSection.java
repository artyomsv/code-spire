package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.review.DecidedFinding;
import dev.codespire.contract.review.Decline;
import dev.codespire.contract.review.DroppedMatch;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.Severity;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * What the posted body says about closed and declined findings (round-aware re-review, slice 3, spec §7): the
 * reconciliation count, then "Declined (N)", so an approval says what it rests on; and, in the note at the top, the new
 * findings left out because they matched a declined one. Every text here is the worker's, never the model's, and the
 * body is escaped once, whole, outside code.
 */
final class DeclinedSection {

    /** How many declined findings are listed before "and N more". */
    static final int LISTED = 10;

    private DeclinedSection() {
    }

    /** The section after the summary: the reconciliation count and the declined list; empty when there is neither. */
    static String after(PostComments command) {
        return MarkdownHtmlEscape.outsideCode(reconciliation(command.verdicts()) + lines(command.declined()));
    }

    private static String reconciliation(List<FindingVerdict> verdicts) {
        if (verdicts.isEmpty()) {
            return "";
        }
        long closed = verdicts.stream().filter(v -> v.status() == FindingVerdict.Status.RESOLVED
                || v.status() == FindingVerdict.Status.ACKNOWLEDGED
                || v.status() == FindingVerdict.Status.SUPERSEDED).count();
        long open = verdicts.size() - closed; // STILL_OPEN + UNCHANGED
        return "\n\n---\n**Reconciliation:** " + closed + " closed · " + open + " still open.";
    }

    /** "**Declined (N):** `path:line` (Major), withdrawn after a reply by `handle`; …." — each thread once. */
    static String lines(List<DecidedFinding> declined) {
        Set<String> seen = new HashSet<>();
        List<DecidedFinding> listed = declined.stream()
                .filter(d -> d.threadRef() == null || seen.add(d.threadRef())).toList();
        if (listed.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder("\n\n**Declined (").append(listed.size()).append("):** ");
        for (int i = 0; i < Math.min(LISTED, listed.size()); i++) {
            out.append(i == 0 ? "" : "; ").append(entry(listed.get(i)));
        }
        if (listed.size() > LISTED) {
            out.append(", and ").append(listed.size() - LISTED).append(" more");
        }
        return out.append('.').toString();
    }

    private static String entry(DecidedFinding declined) {
        return DroppedFindingsNote.codeSpan(DroppedFindingsNote.visible(declined.path()) + ":" + declined.line())
                + " (" + label(declined.severity()) + "), " + how(declined.decline());
    }

    private static String how(Decline decline) {
        if (decline == null) {
            return "declined";
        }
        // A code span, never an @-mention: every round's body would notify each person who declined (review of PR #538).
        String by = decline.actorHandle() == null || decline.actorHandle().isBlank() ? "by a person"
                : "by " + DroppedFindingsNote.codeSpan(decline.actorHandle());
        return switch (decline.source()) {
            case REPLY -> "withdrawn after a reply " + by;
            case THREAD_RESOLVED -> "thread resolved " + by;
            case RECONCILE -> "declined in the thread " + by;
        };
    }

    /** The note on the new findings that matched a declined one and were not posted; empty when none did. */
    static String matched(List<DroppedMatch> dropped) {
        if (dropped.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder("> **Note:** ").append(dropped.size())
                .append(dropped.size() == 1 ? " finding matched a declined finding and was not posted:"
                        : " findings matched a declined finding and were not posted:");
        for (int i = 0; i < Math.min(DroppedFindingsNote.LISTED, dropped.size()); i++) {
            DroppedMatch match = dropped.get(i);
            out.append("\n> - ").append(DroppedFindingsNote.codeSpan(DroppedFindingsNote.visible(match.path()) + ":"
                    + match.line())).append(" (").append(label(match.severity())).append("): ")
                    .append(DroppedFindingsNote.oneLine(match.message()));
        }
        if (dropped.size() > DroppedFindingsNote.LISTED) {
            out.append("\n> - and ").append(dropped.size() - DroppedFindingsNote.LISTED).append(" more");
        }
        return out.append("\n\n").toString();
    }

    private static String label(Severity severity) {
        if (severity == null) {
            return "Unknown";
        }
        String name = severity.name();
        return name.charAt(0) + name.substring(1).toLowerCase(Locale.ROOT);
    }
}
