package dev.codespire.runtime.k8s;

import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.PublishEnd;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * How a permitted publication ended, as its caller reads it. A {@link Finalization} that is not salvaged is tried again
 * by the worker's recovery, so it is given only when no publisher ran. Every other end is salvaged, with a line that
 * names it when the publisher itself printed none: a publication whose end is not known is never tried again.
 */
final class PublicationEnds {
    static final String CANCELLED = "PUBLICATION_CANCELLED";
    static final String UNKNOWN = "PUBLICATION_UNKNOWN";
    static final String HANDOFF_LOST = "HANDOFF_LOST";
    /** The publisher's own word for a store without an answer. The worker then gives the permit back and reports that. */
    static final String STORE_UNAVAILABLE = "STORE_UNAVAILABLE";
    /** The exit of a publication that failed and whose publisher printed no exit of its own. */
    private static final int FAILED = 1;

    private PublicationEnds() {
    }

    /** No publisher was started for a build that somebody cancelled or revoked. */
    static Finalization cancelled(Consumer<String> lines) {
        lines.accept(failedLine(CANCELLED, "The publisher was not started"));
        return Finalization.faulted("publication was cancelled before its publisher started");
    }

    /** The kept work cannot be read, now or later: the claim is gone or lost, or no node can mount it. */
    static Finalization handoffLost(String reason, Consumer<String> lines) {
        lines.accept(failedLine(HANDOFF_LOST, "The build's kept work cannot be read: " + reason));
        return Finalization.salvaged(FAILED, "the kept work cannot be read");
    }

    /** No publisher was started, because its way to the build could not be opened now. The next permit tries again. */
    static Finalization noWayToTheBuild(String reason, Consumer<String> lines) {
        lines.accept(failedLine(STORE_UNAVAILABLE, reason));
        return Finalization.salvaged(FAILED, "the publisher was not started");
    }

    static Finalization of(PublishEnd end, Consumer<String> lines) {
        return switch (end.state()) {
            case ENDED -> Finalization.salvaged(0, "the publisher pod ended and its log was read");
            case NOT_STARTED -> Finalization.faulted("the publisher did not start: " + end.reason());
            case UNREAD -> unknown(end.reason(), lines);
            case BESIDE, RUNNING -> throw new IllegalStateException("a permitted publication ended " + end.state());
        };
    }

    /** After the publisher's own lines: a push it reported still stands. */
    private static Finalization unknown(String reason, Consumer<String> lines) {
        lines.accept(failedLine(UNKNOWN, "It is not known whether the work was pushed: " + reason));
        return Finalization.salvaged(FAILED, "the publication's end is not known");
    }

    /**
     * Whether a pod that never started names its volume as the cause, in the scheduler's words: a claim whose disk is on
     * a node that is gone stays bound, and its pod is never placed.
     */
    static boolean isClaimTrouble(String reason) {
        String text = reason.toLowerCase(Locale.ROOT);
        return text.contains("not scheduled:") && (text.contains("volume") || text.contains("persistentvolumeclaim"));
    }

    /** One line as the publisher image writes a failure, so the worker reads it with the same parser. */
    static String failedLine(String cause, String detail) {
        return "{\"event\":\"failed\",\"cause\":\"" + cause + "\",\"detail\":\"" + escaped(detail) + "\"}";
    }

    private static String escaped(String text) {
        StringBuilder json = new StringBuilder();
        for (char c : text.toCharArray()) {
            if (c == '"' || c == '\\') {
                json.append('\\').append(c);
            } else if (c < ' ') {
                json.append(String.format("\\u%04x", (int) c));
            } else {
                json.append(c);
            }
        }
        return json.toString();
    }
}
