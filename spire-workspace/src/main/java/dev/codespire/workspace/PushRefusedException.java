package dev.codespire.workspace;

import java.util.List;

/**
 * The forge refused the push.
 *
 * <p>Exists because JGit does not raise one. {@code PushCommand.call()} returns per-ref
 * {@code RemoteRefUpdate.Status} values and throws nothing, so a non-fast-forward, an
 * authentication failure and a pre-receive hook refusal all look identical to success unless the
 * result is read. Reported as a refusal rather than a warning because two guarantees depend on it:
 * the forge-side ruleset RUN-TOPOLOGY §6.3 recommends as the second layer of defence, and §5's
 * claim that a crashed run loses only minutes — which holds only while every checkpoint that
 * reported success actually reached the remote.
 */
public class PushRefusedException extends RuntimeException {

    public enum Category { MOVED, ACCESS, POLICY, UNKNOWN, INTERNAL }

    private final Category category;

    public PushRefusedException(Category category) {
        super("The forge refused the push (" + category + ")");
        this.category = category;
    }

    public Category category() {
        return category;
    }

    public boolean isNonFastForward() {
        return category == Category.MOVED;
    }

    public List<String> refusals() {
        return List.of(category.name());
    }

    /** Older callers supply untrusted descriptions without a structured status. */
    public PushRefusedException(List<String> ignored) {
        this(Category.UNKNOWN);
    }

    public static PushRefusedException refused(List<String> ignored) {
        return new PushRefusedException(Category.UNKNOWN);
    }

    public static PushRefusedException branchMoved(List<String> ignored) {
        return new PushRefusedException(Category.MOVED);
    }
}
