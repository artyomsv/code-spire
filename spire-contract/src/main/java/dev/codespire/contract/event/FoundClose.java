package dev.codespire.contract.event;

/**
 * A close that no webhook reported: a read of the forge found it (artyomsv/code-spire#777).
 *
 * @param lastReport the place in the review's history of the last {@code PullRequestEventReceived} before the forge was
 *                   asked (0 for none). A later one, a reopening for example, makes this close too late
 * @param how        how it was found, for the review's history
 */
public record FoundClose(long lastReport, String how) {
}
