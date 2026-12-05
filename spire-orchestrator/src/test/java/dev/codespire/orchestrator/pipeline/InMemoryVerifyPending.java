package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.IntegrationEvent.ReviewGenerated;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@link VerifyPendingStore} in memory, for saga tests (review quality 7c), with the same rules: the first of the answer
 * and the deadline wins and leases the row, and only {@link #done} removes it. Every method is overridden, so no saga
 * test opens a database (CLAUDE.md, saga fakes).
 */
class InMemoryVerifyPending extends VerifyPendingStore {

    private static final class Row {
        final int run;
        final ReviewGenerated generated;
        Winner winner;
        ReviewGenerated post;
        Instant deadline;

        Row(int run, ReviewGenerated generated, Instant deadline) {
            this.run = run;
            this.generated = generated;
            this.deadline = deadline;
        }
    }

    private final Map<String, Row> rows = new LinkedHashMap<>();

    private static String key(String reviewId, String commit, int run) {
        return reviewId + "|" + commit + "|" + run;
    }

    @Override
    public void hold(ReviewGenerated generated, int run, Instant deadline) {
        rows.putIfAbsent(key(generated.reviewId(), generated.commit(), run), new Row(run, generated, deadline));
    }

    @Override
    public boolean claimForAnswer(ReviewGenerated verified, int run, Instant leaseUntil) {
        Row row = rows.get(key(verified.reviewId(), verified.commit(), run));
        if (row == null || row.winner == Winner.DEADLINE) {
            return false;
        }
        row.winner = Winner.ANSWER;
        row.post = verified;
        row.deadline = leaseUntil;
        return true;
    }

    @Override
    public List<Due> claimDue(Instant now, Instant leaseUntil) {
        List<Due> due = new ArrayList<>();
        for (Row row : rows.values()) {
            if (!row.deadline.isAfter(now)) {
                if (row.winner == null) {
                    row.winner = Winner.DEADLINE;
                    row.post = row.generated;
                }
                row.deadline = leaseUntil;
                due.add(new Due(row.run, row.winner, row.post));
            }
        }
        return due;
    }

    @Override
    public void done(String reviewId, String commit, int run) {
        rows.remove(key(reviewId, commit, run));
    }

    int size() {
        return rows.size();
    }

    Winner winnerOf(String reviewId, String commit, int run) {
        Row row = rows.get(key(reviewId, commit, run));
        return row == null ? null : row.winner;
    }
}
