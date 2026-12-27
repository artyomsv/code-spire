package dev.codespire.orchestrator.pipeline;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** The review rows a close reads, in fields; the real one opens a database. */
final class FakeCloseReads extends PullRequestCloseReads {

    /** The stored open reviews the hourly check starts from. */
    final List<OpenReview> open = new ArrayList<>();
    /** The review's row, or null when it has none. It shows "cancelled", so a close publishes no cancel again. */
    Row row = new Row("OPEN", "cancelled", 1, 0);

    @Override
    List<OpenReview> openReviews() {
        return List.copyOf(open);
    }

    @Override
    Optional<Row> find(String reviewId) {
        return Optional.ofNullable(row);
    }
}
