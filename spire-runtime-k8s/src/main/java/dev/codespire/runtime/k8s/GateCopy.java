package dev.codespire.runtime.k8s;

import dev.codespire.runtime.PublishEnd;
import dev.codespire.runtime.RuntimeCallFailedException;
import java.time.Duration;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The log of a gate as it was when the gate had checked every bundle and began to send the build to a build store. That
 * takes minutes, and a pod that is evicted or drained meanwhile can take its log with it. This copy still has the answer.
 *
 * <p>Lines are handed over from one log only, this copy or the one that was read at the end, so no line comes twice.
 */
final class GateCopy {

    /** What a gate prints then. A publisher image that is older never prints it, and then there is never a copy. */
    private static final String DONE = "{\"event\":\"gate_done\"";

    private static final Duration PAUSE = Duration.ofSeconds(5);

    private final Supplier<Optional<String>> log;
    private final Duration pause;
    private long nextLook = System.nanoTime();
    private String copy;

    GateCopy(Supplier<Optional<String>> log) {
        this(log, PAUSE);
    }

    GateCopy(Supplier<Optional<String>> log, Duration pause) {
        this.log = log;
        this.pause = pause;
    }

    /** For a publisher whose log is read at its end only. */
    static GateCopy none() {
        return new GateCopy(Optional::empty);
    }

    /** Reads the log of the pod that still runs, until there is a copy. A read that fails is tried at a later look. */
    void look() {
        if (copy != null || System.nanoTime() - nextLook < 0) {
            return;
        }
        try {
            copy = log.get().filter(GateCopy::isDone).orElse(null);
        } catch (RuntimeCallFailedException | CutLogException unreadable) {
            // The gate still runs, and the read at its end is the one that counts.
        }
        nextLook = System.nanoTime() + pause.toNanos();
    }

    /** The log to use for a pod that ended: its own, unless only the copy has the answer because the log was full and began anew. */
    String orThis(String atTheEnd) {
        return copy == null || isDone(atTheEnd) ? atTheEnd : copy;
    }

    /** The end of a pod whose log cannot be read any more: what the copy has is handed over. */
    PublishEnd unread(String reason, Consumer<String> lines) {
        if (copy != null) {
            copy.lines().forEach(lines);
        }
        return PublishEnd.unread(reason);
    }

    /** A line that is cut is not the gate's word. The text cannot be a part of another line: quotes are escaped there. */
    private static boolean isDone(String text) {
        return text.lines().anyMatch(line -> line.startsWith(DONE) && line.endsWith("}"));
    }
}
