package dev.codespire.publisher;

import dev.codespire.workspace.PublishRepo;

import java.util.Map;
import java.util.Optional;

/**
 * What the gate of a held build does for the build store, after it printed its checkpoint: with a signed link it proves the
 * one bundle that may go there, and sends it. The build is finished by then, so nothing here may cost it: this work has a
 * thread and a time limit of its own ({@link StoreWork}), and the gate ends with its own answer whatever happened.
 *
 * <p>The gate says that it is done before this work starts. So a gate that is killed while it sends the build has given its
 * answer already.
 */
final class GateUpload {

    private final Map<String, String> env;

    /** Null when there is no link, or when a limit is no number. */
    private final StoreBudget budget;

    private GateUpload(Map<String, String> env, StoreBudget budget) {
        this.env = env;
        this.budget = budget;
    }

    /** Called at the start of the process, because the budget counts from there. Never throws. */
    static GateUpload startedNow(Map<String, String> env) {
        if (!isAsked(env)) {
            return new GateUpload(env, null);
        }
        try {
            return new GateUpload(env, StoreBudget.startedNow(env));
        } catch (IllegalArgumentException notANumber) {
            return new GateUpload(env, null);
        }
    }

    private static boolean isAsked(Map<String, String> env) {
        String link = env.get(StoreSettings.PUT_URL);
        return link != null && !link.isBlank();
    }

    /**
     * What proves the bundle to send. Without a link this gate can send nothing, and nobody else reads its handoff to send
     * it later, so there is nothing to prove.
     */
    StoreBundle bundleOf(PublisherConfig config, PublicationPolicy policy, PublishRepo clone) {
        return isAsked(env) ? StoreBundle.of(config, policy, clone) : StoreBundle.none(config);
    }

    /**
     * Called once every bundle passed the gate. Never throws, and never holds the gate longer than its budget and a grace.
     *
     * @param head the last checkpoint that was printed, or null when none was
     */
    void run(StoreBundle bundle, String head, OutcomeWriter outcome) {
        if (head == null) {
            return;
        }
        outcome.gateDone(head);
        if (!bundle.isAskedFor(head)) {
            return;
        }
        if (budget == null) {
            outcome.storeFailed(HandoffUpload.MISCONFIGURED);
        } else {
            new StoreWork(budget).run(outcome, (limit, lines) -> {
                Optional<String> proved = bundle.report(head, limit, lines);
                bundle.close(); // Its files are as large as those of the upload, and the disk need not hold both.
                proved.ifPresent(sha256 -> new HandoffUpload(env, limit).run(sha256, lines));
            });
        }
        // The upload may take minutes, and then a log that is full loses its first part. So the answer is in both parts.
        outcome.repeatAnswer();
        outcome.gateDone(head);
    }
}
