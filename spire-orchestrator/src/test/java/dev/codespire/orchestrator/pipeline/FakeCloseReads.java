package dev.codespire.orchestrator.pipeline;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** The review rows a close reads, in fields; the real one opens a database. */
public final class FakeCloseReads extends PullRequestCloseReads {

    /** The stored open reviews the hourly check starts from. */
    final List<OpenReview> open = new ArrayList<>();
    /** Whether the review has a row. */
    boolean registered = true;
    boolean archived;
    /** The place of the last report of the pull request in the review's history. */
    public long lastReport = 1;

    @Override
    List<OpenReview> openReviews() {
        return List.copyOf(open);
    }

    @Override
    Optional<Row> find(String reviewId) {
        return registered ? Optional.of(new Row(archived, lastReport)) : Optional.empty();
    }
}
