package dev.codespire.contract.port;

import java.time.Instant;

/**
 * What a page calls a pull request, and when it was merged; each is null when the forge did not say. For display only.
 * A title is a person's text, so {@link #toString} leaves it out.
 */
public record PullRequestHeading(String title, Instant mergedAt) {
    @Override
    public String toString() {
        return "PullRequestHeading[mergedAt=" + mergedAt + "]";
    }
}
