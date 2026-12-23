package dev.codespire.workspace;

import dev.codespire.workspace.PushRefusedException.Category;
import java.util.EnumSet;
import java.util.Locale;
import java.util.regex.Pattern;
import org.eclipse.jgit.transport.PushResult;
import org.eclipse.jgit.transport.RemoteRefUpdate;
import org.eclipse.jgit.transport.RemoteRefUpdate.Status;

/** Consume both channels of remote text here. No raw message or ref survives. */
final class PushResponse {
    private static final Pattern INTERNAL = Pattern.compile("\\b(?:internal error|fatal error in commit_refs_rules)\\b");
    private static final Pattern RULE_ENGINE = Pattern.compile("\\bcommit_refs_rules\\b");

    private PushResponse() {}

    static void check(Iterable<PushResult> results) {
        EnumSet<Category> failures = EnumSet.noneOf(Category.class);
        int count = 0;
        for (PushResult result : results) {
            if (result.getRemoteUpdates().isEmpty()) failures.add(Category.UNKNOWN);
            for (RemoteRefUpdate update : result.getRemoteUpdates()) {
                count++;
                inspect(update, result.getMessages(), failures);
            }
        }
        if (count == 0) failures.add(Category.UNKNOWN);
        if (count != 1 && failures.contains(Category.INTERNAL)) failures.add(Category.UNKNOWN);
        // Declaration order puts every permanent refusal before INTERNAL.
        if (!failures.isEmpty()) throw new PushRefusedException(failures.iterator().next());
    }

    private static void inspect(RemoteRefUpdate update, String messages, EnumSet<Category> failures) {
        Status status = update.getStatus();
        if (status != Status.OK && status != Status.UP_TO_DATE) {
            failures.add(classify(status, update.getMessage(), messages));
        }
    }

    static Category classify(Status status, String message, String messages) {
        String text = (message + " " + messages).toLowerCase(Locale.ROOT);
        if (status == Status.REJECTED_NONFASTFORWARD || status == Status.REJECTED_REMOTE_CHANGED
                || contains(text, "non-fast-forward", "non fast forward", "stale info", "ref changed",
                        "branch moved", "ref moved", "stale ref", "fetch first", "but expected", "remote changed")) return Category.MOVED;
        if (contains(text, "permission", "access", "unauthorized", "forbidden", "not allowed", "denied",
                "authentication", "not authorized", "write privilege", "http 401", "http 403")) return Category.ACCESS;
        if (status == Status.REJECTED_NODELETE || contains(text.replace("commit_refs_rules", ""),
                "rule", "protected", "protection", "policy", "hook declined", "prohibited", "must be signed",
                "required status", "violation", "restricted")) return Category.POLICY;
        if (status == Status.REJECTED_OTHER_REASON && INTERNAL.matcher(text).find()
                && RULE_ENGINE.matcher(text).find()) return Category.INTERNAL;
        return Category.UNKNOWN;
    }

    private static boolean contains(String text, String... signals) {
        for (String signal : signals) {
            if (text.contains(signal)) return true;
        }
        return false;
    }
}
