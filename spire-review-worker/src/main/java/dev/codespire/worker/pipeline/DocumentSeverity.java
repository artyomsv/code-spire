package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.DocumentPaths;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.FindingCategory;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewRound;
import dev.codespire.contract.review.Severity;

/**
 * Documents do not block (severity ladder, spec section 2): a Blocker in a document stays one only when it is a security
 * finding, such as a secret; any other becomes a Major. The orchestrator then needs no category: in a document only a
 * Blocker blocks.
 */
final class DocumentSeverity {

    private DocumentSeverity() {
    }

    /** The result with document Blockers lowered; unchanged without a round, or where documents may block. */
    static ReviewResult capped(ReviewResult result, ReviewRound round) {
        if (round == null || round.documentsBlock() || result.findings().stream().noneMatch(DocumentSeverity::tooHigh)) {
            return result;
        }
        return result.withFindings(result.findings().stream()
                .map(finding -> tooHigh(finding) ? finding.withSeverity(Severity.MAJOR) : finding).toList());
    }

    private static boolean tooHigh(Finding finding) {
        return finding.severity() == Severity.BLOCKER && finding.category() != FindingCategory.CORRECTNESS
                && DocumentPaths.isDocument(finding.path());
    }
}
