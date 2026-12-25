package dev.codespire.orchestrator.readmodel;

import com.fasterxml.jackson.annotation.JsonValue;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.orchestrator.provider.ProviderTypes;
import dev.codespire.orchestrator.repository.BlockingRule;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The newest review of a pull request in short, for the Review step of the work item that delivered it
 * (artyomsv/code-spire#624): the verdict, the round, and one line for each finding with its state and the link to its
 * comment. What is open and what blocks come from the counts the review page, the verdict and the land gate use
 * ({@link OpenFindingCounts}, {@link BlockingRule}), so the two screens never disagree.
 *
 * <p>It reads the database on the caller's connection and asks no forge. The messages may quote source: never log them.
 */
@ApplicationScoped
public class PullRequestFindings {

    private static final Logger LOG = Logger.getLogger(PullRequestFindings.class);

    /** The longest text of a finding shown here, in code points; the review page has the whole message. */
    static final int MAX_LINE = 240;

    @Inject
    ReviewProjection reviews;

    @Inject
    DeferredFindings deferred;

    @Inject
    ReviewEvidence evidence;

    /** What became of a finding. The first two are open. */
    public enum State {
        /** Raised by the newest run. */
        NEW,
        /** Raised by an earlier run, or by a person in a thread, and not fixed. */
        STILL_OPEN,
        FIXED,
        /** A person with push access declined it. */
        DECLINED,
        /** The reviewer accepted it as it is, and nobody declined it. */
        ACKNOWLEDGED,
        SUPERSEDED,
        /** The round did not post it (severity ladder), so it has no comment and never blocks. */
        NOT_POSTED;

        @JsonValue
        public String slug() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * One finding.
     *
     * @param sev      the dashboard's severity slug
     * @param loc      {@code path:line}, or a path alone
     * @param message  the first line of the finding's text, cut at {@link #MAX_LINE}
     * @param blocking an open finding that the repository's rule blocks on
     * @param url      its comment on the forge; null when it has none, or the forge's threads have no address
     * @param round    the round that did not post it; null for every other state
     */
    public record Line(State state, String sev, String loc, String message, boolean blocking, String url, Integer round) {
    }

    /**
     * The newest review of a pull request.
     *
     * @param status          the review's status, as the reviews list shows it
     * @param verdict         the posted verdict's slug; null while none is posted, or where the forge takes none
     * @param round           the round of the last posted review; null when none is posted, or it cannot be read
     * @param url             the posted review on the forge; null when the forge reported none
     * @param blockApprovalAt the level that blocks in that round
     * @param unreadable      the stored findings are damaged or missing, so what is open is not known
     * @param blocking        how many open findings block; null when unreadable
     * @param findings        blocking first, then open by severity, then closed, then not posted; empty when unreadable
     */
    public record Summary(String id, String workspace, String slug, long pr, String status, boolean degraded,
                          String verdict, Integer round, String url, String blockApprovalAt, boolean unreadable,
                          Integer blocking, List<Line> findings) {

        public Summary {
            findings = List.copyOf(findings);
        }
    }

    /** The review of {@code pullRequest} in a registered repository; empty when the reviewer has not seen it. */
    public Optional<Summary> of(Connection c, UUID repositoryId, PullRequestRef pullRequest) throws SQLException {
        String reviewId = reviewOf(c, repositoryId, pullRequest.number());
        ReviewProjection.ReviewRow row = reviewId == null ? null : reviews.loadRow(c, reviewId);
        if (row == null) {
            return Optional.empty();
        }
        OpenFindingCounts.PostedRule posted = OpenFindingCounts.postedRuleOf(c, reviewId);
        if (!readable(row)) {
            LOG.warnf("The stored findings of %s cannot be read, so its work item shows none", reviewId);
            return Optional.of(summary(row, posted, null));
        }
        List<ReviewProjection.ReconciliationEntry> closed = reviews
                .parseReconciliationEntries(row.reconciliationJson(), reviewId).stream()
                .filter(entry -> closedState(entry) != null).toList();
        Links links = new Links(row.providerType(), pullRequest.url(), ReviewThreadIndex.of(c, reviewId),
                closed.stream().map(ReviewProjection.ReconciliationEntry::threadRef).collect(Collectors.toSet()));

        List<Line> lines = new ArrayList<>(openLines(reviews.openCounts(row), posted.rule(), links));
        closed.forEach(entry -> lines.add(closedLine(entry, links)));
        deferred.readableOf(c, reviewId).forEach(finding -> lines.add(deferredLine(finding)));
        return Optional.of(summary(row, posted, lines));
    }

    /** A damaged column reads as an empty list, which would show a blocked pull request as clean. */
    private boolean readable(ReviewProjection.ReviewRow row) {
        ReviewEvidence.Stored stored = new ReviewEvidence.Stored(row.id(), row.findingsJson(), row.openFindingsJson(),
                row.reconciliationJson());
        return "completed".equals(row.status()) ? evidence.complete(stored) : evidence.undamaged(stored);
    }

    /** @param lines null when the stored findings cannot be read */
    private static Summary summary(ReviewProjection.ReviewRow row, OpenFindingCounts.PostedRule posted, List<Line> lines) {
        boolean unreadable = lines == null;
        Integer blocking = unreadable ? null : (int) lines.stream().filter(Line::blocking).count();
        return new Summary(row.id(), row.workspace(), row.slug(), row.pr(), row.status(), row.degraded(),
                ReviewProjection.verdictSlug(row.postedVerdict()), posted.round(),
                ProviderTypes.webLink(ReviewProjection.reviewUrl(row)), posted.rule().level().name(), unreadable, blocking,
                unreadable ? List.of() : lines);
    }

    private static Line closedLine(ReviewProjection.ReconciliationEntry entry, Links links) {
        return new Line(closedState(entry), entry.sev(), entry.loc(), firstLine(entry.msg()), false,
                links.of(entry.threadRef()), null);
    }

    private static Line deferredLine(DeferredFindings.DeferredFinding finding) {
        return new Line(State.NOT_POSTED, ReviewProjection.severitySlug(finding.severity()),
                finding.path() + ":" + finding.line(), firstLine(finding.message()), false, null, finding.round());
    }

    private static String reviewOf(Connection c, UUID repositoryId, long number) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT review_id FROM review_status"
                + " WHERE repository_id = ? AND pr_id = ? ORDER BY updated_at DESC LIMIT 1")) {
            ps.setObject(1, repositoryId);
            ps.setLong(2, number);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** The open findings, blocking first and then the most severe; equal ones keep the order they were counted in. */
    private static List<Line> openLines(OpenFindingCounts counts, BlockingRule rule, Links links) {
        record Ranked(Severity severity, Line line) {
        }
        List<Ranked> ranked = new ArrayList<>();
        int newlyRaised = counts.open() - counts.carriedOver(); // the newest run's own findings are counted first
        for (OpenFindingCounts.OpenFinding finding : counts.openFindings()) {
            OpenFindingCounts.Located source = finding.source();
            State state = ranked.size() < newlyRaised ? State.NEW : State.STILL_OPEN;
            ranked.add(new Ranked(finding.severity(), new Line(state, ReviewProjection.severitySlug(finding.severity()),
                    source.loc(), firstLine(source.msg()), rule.blocks(finding.path(), finding.severity()),
                    links.of(source.threadRef() != null ? source.threadRef() : links.at(source.loc())),
                    null)));
        }
        return ranked.stream().sorted(Comparator.comparing((Ranked r) -> !r.line().blocking())
                .thenComparing(Ranked::severity, Comparator.comparingInt(PullRequestFindings::rank)))
                .map(Ranked::line).toList();
    }

    private static int rank(Severity severity) {
        return switch (severity) {
            case BLOCKER -> 0;
            case MAJOR -> 1;
            case MINOR -> 2;
            case INFO, NIT -> 3;
        };
    }

    /** What closed a tracked finding; null while it is open, and for a status this version does not know. */
    private static State closedState(ReviewProjection.ReconciliationEntry entry) {
        if (entry.declined()) {
            return State.DECLINED;
        }
        if (FindingVerdict.Status.RESOLVED.name().equals(entry.status())) {
            return State.FIXED;
        }
        if (FindingVerdict.Status.ACKNOWLEDGED.name().equals(entry.status())) {
            return State.ACKNOWLEDGED;
        }
        return FindingVerdict.Status.SUPERSEDED.name().equals(entry.status()) ? State.SUPERSEDED : null;
    }

    /** The first line with text, cut at {@link #MAX_LINE} code points. */
    static String firstLine(String message) {
        String line = message == null ? "" : message.lines().map(String::strip).filter(text -> !text.isEmpty())
                .findFirst().orElse("");
        return line.codePointCount(0, line.length()) <= MAX_LINE ? line
                : line.substring(0, line.offsetByCodePoints(0, MAX_LINE)) + "…";
    }

    /**
     * The addresses of a pull request's finding comments.
     *
     * @param closedThreads the threads that closed findings own
     */
    private record Links(String providerType, String pullRequestUrl, ReviewThreadIndex threads,
                         Set<String> closedThreads) {

        String of(String threadRef) {
            return threads.summaryRefs().contains(threadRef) ? null
                    : ProviderTypes.commentUrl(providerType, pullRequestUrl, threadRef);
        }

        /** The thread posted at {@code loc}; never one that a closed finding owns, whose line was flagged again. */
        String at(String loc) {
            String threadRef = threads.threadByLoc().get(loc);
            return threadRef == null || closedThreads.contains(threadRef) ? null : threadRef;
        }
    }
}
