package dev.codespire.llm;

import dev.codespire.contract.review.DecidedFinding;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.PriorFinding;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * A pull request's declined findings as a review prompt shows them: each with how it was closed and the verdict's note
 * (the person's reason), so the model does not raise it again. Every value is put on one line. Pure.
 */
public final class DecidedFindings {

    private DecidedFindings() {
    }

    /** One line per finding: {@code - path:line — message (declined: reason)}. */
    public static String lines(List<DecidedFinding> decided) {
        StringBuilder out = new StringBuilder();
        for (DecidedFinding finding : decided) {
            out.append("- ").append(oneLine(finding.path())).append(':').append(finding.line()).append(" — ")
                    .append(annotated(finding)).append('\n');
        }
        return out.toString();
    }

    /**
     * {@code alreadyReported} and then each decided finding as an already-reported one, its message followed by how it
     * was closed: the API review prompt lists both under "Already reported — do not re-report".
     */
    public static List<PriorFinding> withReported(List<PriorFinding> alreadyReported, List<DecidedFinding> decided) {
        if (decided == null || decided.isEmpty()) {
            return alreadyReported;
        }
        List<PriorFinding> all = new ArrayList<>(alreadyReported);
        for (DecidedFinding finding : decided) {
            all.add(new PriorFinding(oneLine(finding.path()), finding.line(), finding.severity(), annotated(finding),
                    null));
        }
        return all;
    }

    private static String annotated(DecidedFinding finding) {
        String how = how(finding.status());
        String note = oneLine(finding.note());
        return oneLine(finding.message()) + " (" + how + (note.isEmpty() ? "" : ": " + note) + ")";
    }

    /** A value on one line: a line break inside a stored message or note can never start another entry of the list. */
    static String oneLine(String value) {
        return value == null ? "" : value.replaceAll("\\s+", " ").strip();
    }

    private static String how(FindingVerdict.Status status) {
        if (status == null) {
            return "closed";
        }
        return switch (status) {
            case ACKNOWLEDGED -> "declined";
            case RESOLVED -> "fixed";
            case SUPERSEDED -> "no longer applies";
            default -> status.name().toLowerCase(Locale.ROOT);
        };
    }
}
