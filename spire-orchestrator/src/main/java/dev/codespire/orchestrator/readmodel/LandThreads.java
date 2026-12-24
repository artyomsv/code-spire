package dev.codespire.orchestrator.readmodel;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.review.Severity;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.repository.BlockingRule;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The review threads a land approval may resolve (artyomsv/code-spire#655): the bot's own finding threads that hold an
 * open finding and no finding the {@link BlockingRule} blocks on. The open counts are no use here: they keep one finding
 * for each place, so a blocker that shares a thread with a lesser finding would be hidden. Every stored entry is read.
 *
 * <p>It fails closed. A review that is not the posted, whole review of the head, a column or a severity that cannot be
 * read, or a rule that cannot be determined gives no list at all, and nothing is resolved from it. It only reads:
 * resolving a thread on the forge changes no finding, so the finding is neither declined nor taken off a list.
 */
@ApplicationScoped
public class LandThreads {

    private static final Logger LOG = Logger.getLogger(LandThreads.class);
    private static final Pattern LINE = Pattern.compile(":\\d+$");
    /** The severities a review stores. The display reads any other text as INFO, which would be leave to close a thread. */
    private static final Set<String> SEVERITIES = Set.of("critical", "warning", "suggestion", "nit");
    private static final Set<String> CLOSED = Set.of("RESOLVED", "ACKNOWLEDGED", "SUPERSEDED");

    @Inject
    ReadSnapshot snapshot;

    @Inject
    EncryptionService encryption;

    @Inject
    ObjectMapper mapper;

    /**
     * One thread as the decision lists it: its reference, place, severity name, and whether the finding would block
     * outside a document, which is then the reason it does not.
     */
    public record Listed(String ref, String loc, String severity, boolean document) {
    }

    private record Entry(String severitySlug, String loc, String threadRef) {
    }

    private record Thread(String ref, String loc, boolean listable) {
    }

    /** @return the threads, none included; null when the review of {@code head} could not be read as a whole */
    public List<Listed> of(String reviewId, String head) {
        try {
            // Outside the caller's transaction: a failed read here must not fail the decision that asks.
            return QuarkusTransaction.suspendingExisting().call(() -> snapshot.read(c -> read(c, reviewId, head)));
        } catch (RuntimeException unreadable) {
            // The type only: a parse failure's message can quote a finding.
            LOG.warnf("The review threads of %s could not be read (%s); a land approval resolves none", reviewId,
                    unreadable.getClass().getSimpleName());
            return null;
        }
    }

    /** The findings, the threads and the rule of one moment: a review posted in between would mix two rounds. */
    private List<Listed> read(Connection c, String reviewId, String head) throws SQLException {
        List<Entry> open = openFindings(c, reviewId, head);
        if (open == null) {
            return null;
        }
        List<Thread> threads = threads(c, reviewId);
        return listed(open, threads, OpenFindingCounts.provenRuleOf(c, reviewId));
    }

    private static List<Listed> listed(List<Entry> open, List<Thread> threads, BlockingRule rule) {
        Map<String, Listed> listed = new LinkedHashMap<>();
        for (Entry finding : open) {
            Severity severity = ReviewProjection.severityFromSlug(finding.severitySlug());
            if (rule.blocks(LINE.matcher(finding.loc()).replaceFirst(""), severity)) {
                continue;
            }
            Thread thread = threadOf(finding, threads);
            if (thread != null && thread.listable()) {
                listed.putIfAbsent(thread.ref(), new Listed(thread.ref(), finding.loc(), severity.name(),
                        rule.level().blocks(severity)));
            }
        }
        // A blocking finding holds every thread at its place, an older one it was posted to before included.
        for (Entry finding : open) {
            if (rule.blocks(LINE.matcher(finding.loc()).replaceFirst(""), ReviewProjection.severityFromSlug(finding.severitySlug()))) {
                listed.remove(finding.threadRef());
                threads.stream().filter(thread -> finding.loc().equals(thread.loc())).forEach(thread -> listed.remove(thread.ref()));
            }
        }
        return List.copyOf(listed.values());
    }

    /** The finding's thread: the newest at its place, else the one its entry names. Null when it has none. */
    private static Thread threadOf(Entry finding, List<Thread> threads) {
        Thread named = null;
        Thread placed = null;
        for (Thread thread : threads) {
            if (thread.ref().equals(finding.threadRef())) {
                named = thread;
            }
            if (finding.loc().equals(thread.loc()) && thread.listable()) {
                placed = thread;
            }
        }
        return placed == null ? named : placed;
    }

    /** Every open finding of the posted, whole review of {@code head}; null when the row holds no such review. */
    private List<Entry> openFindings(Connection c, String reviewId, String head) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT status, degraded, commit_sha, last_posted_commit, findings_json,"
                + " open_findings_json, reconciliation_json FROM review_status WHERE review_id = ?")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || !"completed".equals(rs.getString("status")) || rs.getBoolean("degraded")
                        || !head.equals(rs.getString("commit_sha")) || !head.equals(rs.getString("last_posted_commit"))) {
                    return null;
                }
                List<Entry> open = new ArrayList<>();
                addOpen(open, rs.getString("findings_json"), reviewId);
                addOpen(open, rs.getString("open_findings_json"), reviewId);
                addOpen(open, rs.getString("reconciliation_json"), reviewId);
                return open;
            }
        }
    }

    /** Adds a column's open entries. An entry without a severity or a place cannot be judged, so it fails the read. */
    private void addOpen(List<Entry> open, String stored, String reviewId) {
        if (stored == null || stored.isBlank()) {
            return;
        }
        String json;
        try {
            json = encryption.decryptString(stored, reviewId);
        } catch (RuntimeException notEncrypted) {
            json = stored; // legacy plaintext row
        }
        JsonNode entries = parsed(json);
        if (!entries.isArray()) {
            throw new IllegalStateException("A findings column held no list");
        }
        for (JsonNode entry : entries) {
            // Only a verdict carries a status.
            if (CLOSED.contains(entry.path("status").asText(""))) {
                continue;
            }
            if (!entry.path("sev").isTextual() || !entry.path("loc").isTextual()) {
                throw new IllegalStateException("A finding named no severity or no place");
            }
            if (!SEVERITIES.contains(entry.path("sev").asText())) {
                throw new IllegalStateException("A finding had a severity that no review stores");
            }
            open.add(new Entry(entry.path("sev").asText(), entry.path("loc").asText(), entry.path("threadRef").asText(null)));
        }
    }

    private JsonNode parsed(String json) {
        try {
            return mapper.readTree(json);
        } catch (JsonProcessingException unreadable) {
            throw new IllegalStateException("A findings column held no JSON"); // no cause: its message quotes the text
        }
    }

    /** The review's threads, oldest first. Only a finding thread the bot posted, not yet resolved by it, is listable. */
    private static List<Thread> threads(Connection c, String reviewId) throws SQLException {
        List<Thread> threads = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT thread_ref, path, line, is_summary, resolved, is_finding"
                + " FROM review_thread WHERE review_id = ? ORDER BY seq")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String path = rs.getString("path");
                    int line = rs.getInt("line");
                    boolean noLine = rs.wasNull(); // at once: it answers for the column read last
                    threads.add(new Thread(rs.getString("thread_ref"), path == null || noLine ? null : path + ":" + line,
                            rs.getBoolean("is_finding") && !rs.getBoolean("is_summary") && !rs.getBoolean("resolved")));
                }
            }
        }
        return threads;
    }
}
