package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.scm.InlineAnchor;
import dev.codespire.contract.scm.ReviewSubmission.InlineComment;
import dev.codespire.contract.scm.Side;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The page reads of one look at a pull request's reviews. All pages of one instance share one time limit, so a slow
 * GitHub cannot hold the caller for a limit per page (artyomsv/code-spire#727). Past it, the next read fails.
 */
final class GitHubReviewReads {

    private static final int PAGE = 100;

    private final GitHubClient client;
    private final String pullPath;
    private final long end;

    /** @param limit for all reads together, counted from now */
    GitHubReviewReads(GitHubClient client, String pullPath, Duration limit) {
        this.client = client;
        this.pullPath = pullPath;
        this.end = System.nanoTime() + limit.toNanos();
    }

    /** Every review of the pull request, oldest first. */
    List<JsonNode> reviews() {
        return rows("/reviews");
    }

    /**
     * Each submitted anchor's comment id, keyed by {@link InlineAnchor#anchorKey()}, read back from the
     * pull request's comment list filtered to this review. Not from {@code /reviews/{id}/comments}: live
     * on 2026-10-16 that list answered in the legacy shape — {@code path} and {@code position} only,
     * {@code line}/{@code side}/{@code start_line} null — so nothing matched and a comment that was on
     * GitHub was reported as not posted. The pull request's list carries {@code line}, {@code side} and
     * {@code pull_request_review_id}.
     */
    Map<String, String> threads(String reviewId, List<InlineComment> comments) {
        Map<String, String> byKey = new LinkedHashMap<>();
        if (comments.isEmpty()) {
            return byKey;
        }
        for (int page = 1; ; page++) {
            JsonNode rows = page("/comments", page);
            for (JsonNode row : rows) {
                if (row.hasNonNull("in_reply_to_id")) continue;
                if (reviewId.equals(row.path("pull_request_review_id").asText(""))) {
                    comments.stream().filter(comment -> matches(row, comment.anchor()))
                            .forEach(comment -> byKey.putIfAbsent(comment.anchor().anchorKey(), GitHubReviewApi.requiredId(row)));
                }
            }
            if (rows.size() < PAGE || byKey.size() == comments.size()) break;
        }
        return byKey;
    }

    /**
     * GitHub's {@code line} is the END of a range and {@code start_line} its start; the anchor key is the
     * START line ({@link InlineAnchor#anchorKey()}). So: same path, same side, and {@code start_line}
     * when present else {@code line} equals the anchor's line.
     */
    static boolean matches(JsonNode row, InlineAnchor anchor) {
        boolean old = anchor.side() == Side.OLD;
        Integer line = old ? anchor.oldLine() : anchor.newLine();
        // GitHub nulls line/start_line once the head moves past the comment and keeps the original
        // pair; the anchor was resolved against the reviewed head, so the original is the match.
        int start = row.hasNonNull("start_line") ? row.path("start_line").asInt()
                : row.hasNonNull("original_start_line") ? row.path("original_start_line").asInt()
                : row.hasNonNull("line") ? row.path("line").asInt()
                : row.path("original_line").asInt(-1);
        if (start < 1) throw new dev.codespire.contract.port.CommentSink.LookupIncomplete();
        return line != null && line == start
                && anchor.path().equals(row.path("path").asText(""))
                && (old ? "LEFT" : "RIGHT").equals(row.path("side").asText(""));
    }

    List<JsonNode> comments() {
        return rows("/comments");
    }

    private List<JsonNode> rows(String list) {
        List<JsonNode> rows = new ArrayList<>();
        for (int page = 1; ; page++) {
            JsonNode pageRows = page(list, page);
            pageRows.forEach(rows::add);
            if (pageRows.size() < PAGE) {
                break;
            }
        }
        return rows;
    }

    private JsonNode page(String list, int number) {
        return read(pullPath + list + "?per_page=" + PAGE + "&page=" + number);
    }

    private JsonNode read(String path) {
        Duration left = Duration.ofNanos(end - System.nanoTime());
        if (left.isNegative() || left.isZero()) {
            throw new UncheckedIOException(new HttpTimeoutException("GitHub API GET " + path
                    + " was not made: the reads before it used the whole time limit"));
        }
        JsonNode page = client.getJsonWithin(path, left);
        if (!page.isArray()) {
            // For example a proxy's notice with HTTP 200. Read as an empty page, it would mean "no review".
            throw new UncheckedIOException(new IOException("GitHub API GET " + path + " did not answer a list"));
        }
        return page;
    }
}
