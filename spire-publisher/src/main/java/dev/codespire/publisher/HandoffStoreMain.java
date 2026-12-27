package dev.codespire.publisher;

import java.io.PrintStream;
import java.util.Map;

/**
 * Uploads a finished build ({@code spire-handoff-store}), after its agent has ended. It prints one line:
 * {@code {"event":"stored","bytes":n}} or {@code {"event":"store_failed","cause":"..."}}. It holds no credential of the
 * forge and no key of the store.
 */
public final class HandoffStoreMain {

    private HandoffStoreMain() {
    }

    public static void main(String[] args) {
        System.exit(run(System.getenv(), System.out));
    }

    /** @return 0 when the object is in the store, else 1 */
    static int run(Map<String, String> env, PrintStream stdout) {
        OutcomeWriter outcome = new OutcomeWriter(stdout).hiding(StoreSettings.secretsIn(env));
        StoreBudget budget;
        String bundle;
        try {
            budget = StoreBudget.startedNow(env);
            bundle = Env.required(env, StoreSettings.BUNDLE);
            CorporateTransport.apply(env);
        } catch (RuntimeException misconfigured) {
            outcome.storeFailed(HandoffUpload.MISCONFIGURED);
            return 1;
        }
        return new HandoffUpload(env, budget).run(bundle, outcome) ? 0 : 1;
    }
}
