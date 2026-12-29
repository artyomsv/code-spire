package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.ReviewResult;

import java.util.List;

import dev.codespire.contract.review.ReviewVerdict;

final class ReviewText {
    /**
     * The run's token on the header line, as an HTML comment the forge does not render. The look-first
     * ({@code findReview}) matches on that first line, so a redelivery of this run finds its own
     * half-posted review and a re-run on the same head — which clears the worker's claims — does not
     * reuse the earlier run's review (spire-test PR 55, 2026-10-16). No token: no marker (D10).
     */
    static String withRunMarker(String body, String runToken) {
        return withRunMarker(body, runToken, 1);
    }

    static String withRunMarker(String body, String runToken, int part) {
        if (runToken == null || runToken.isBlank()) {
            return body;
        }
        int end = body.indexOf('\n');
        String marker = " <!-- code-spire-run:" + runToken + " --> <!-- code-spire-part:" + part + " -->";
        return end < 0 ? body + marker : body.substring(0, end) + marker + body.substring(end);
    }

    static String withVerdictLine(String body, ReviewVerdict assessment) {
        String line = "**Verdict:** " + (assessment == ReviewVerdict.APPROVE ? "approve" : "changes requested") + "\n\n";
        int cut = body.indexOf("\n\n");
        return cut < 0 ? body + "\n\n" + line : body.substring(0, cut + 2) + line + body.substring(cut + 2);
    }


    String renderInline(Finding finding) {
        StringBuilder sb = new StringBuilder();
        sb.append("**").append(finding.severity()).append("** ").append(finding.message());
        if (finding.scenario() != null && !finding.scenario().isBlank()) {
            // The concrete failing input or state the finding rests on (review quality increment 7a).
            sb.append("\n\n**Failure scenario:** ").append(finding.scenario().strip());
        }
        if (finding.suggestion() != null && !finding.suggestion().isBlank()) {
            // fenced code block: rendered inert, applied only by a human
            sb.append("\n\nSuggestion:\n```\n").append(finding.suggestion()).append("\n```");
        }
        // Unescaped: the comment it goes into is escaped whole, since text around it changes what its Markdown means.
        return sb.toString();
    }

    String renderSummary(ReviewResult review, List<Finding> unanchored,
                                 List<Finding> failed, String commit, int suppressedCount) {
        StringBuilder sb = new StringBuilder();
        sb.append("### Code Spire review (`").append(commit).append("`)\n\n");
        sb.append(PartialReviewNote.markdown(review));
        sb.append(DroppedFindingsNote.summaryAndList(review)).append('\n');
        if (!review.findings().isEmpty()) {
            sb.append("\n**Findings:** ").append(review.findings().size()).append('\n');
        }
        appendFindingList(sb, "\nNot anchorable to the diff (cited lines not in the change):\n", unanchored);
        appendFindingList(sb, "\nCould not be posted inline (SCM error):\n", failed);
        if (suppressedCount > 0) {
            // Said out loud, on the artefact the author actually reads, because a filter nobody can
            // see is the failure mode this whole design avoids: if a learned preference is wrong,
            // the only way anyone finds out is by noticing the count and going to look.
            sb.append("\n_").append(suppressedCount)
                    .append(suppressedCount == 1 ? " finding was" : " findings were")
                    .append(" hidden by a learned preference an operator approved ")
                    .append("(Settings -> Memory). Switching that preference off brings them ")
                    .append("back on the next review._\n");
        }
        sb.append("\nRun `/finding` in any inline thread to file what you discussed there as a tracked finding.\n");
        return escapeHtml(sb.toString());
    }

    private void appendFindingList(StringBuilder sb, String heading, List<Finding> findings) {
        if (findings.isEmpty()) {
            return;
        }
        sb.append(heading);
        for (Finding f : findings) {
            sb.append("- `").append(f.path()).append(':').append(f.range().startLine())
                    .append("` — ").append(f.severity()).append(' ').append(f.message()).append('\n');
            if (f.scenario() != null && !f.scenario().isBlank()) {
                // A finding posted only here keeps its evidence too (7a, review of PR #497); one line, so the list
                // item stays one item.
                sb.append("  **Failure scenario:** ").append(f.scenario().strip().replaceAll("\\s*\\R\\s*", " "))
                        .append('\n');
            }
        }
    }

    /** Raw HTML in a finished comment is escaped outside Markdown code; code keeps its text, so `List<Double>` reads as written. */
    private static String escapeHtml(String text) {
        return MarkdownHtmlEscape.outsideCode(text);
    }
}
