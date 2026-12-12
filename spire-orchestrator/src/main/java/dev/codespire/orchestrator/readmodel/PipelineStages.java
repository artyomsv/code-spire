package dev.codespire.orchestrator.readmodel;

import java.util.List;

/** The pipeline stepper of a review's page: the state of each step, from the review's status and stage. */
final class PipelineStages {

    private static final List<String> STEPS = List.of("Received", "Diff", "Context", "Review", "Comments", "Done");

    private PipelineStages() {
    }

    static List<String> of(String status, int stage) {
        String[] s = new String[STEPS.size()];
        for (int i = 0; i < s.length; i++) {
            s[i] = "pending";
        }
        switch (status) {
            case "completed" -> java.util.Arrays.fill(s, "done");
            case "observed" -> s[0] = "done";
            case "failed" -> {
                int f = Math.min(Math.max(stage, 0), s.length - 1);
                for (int i = 0; i < f; i++) {
                    s[i] = "done";
                }
                s[f] = "failed";
            }
            // "refused" belongs with these and NOT with "failed": the steps that ran really did run
            // (a pre-spend refusal has already fetched its diff and assembled its context), and no step
            // failed, because nothing failed. Falling through to default drew all six grey, telling the
            // operator neither had happened -- the same "a refusal is not a failure" split ADR-025 makes
            // for the status itself.
            case "cancelled", "superseded", "refused" -> {
                int done = Math.min(Math.max(stage, 0), s.length);
                for (int i = 0; i < done; i++) {
                    s[i] = "done";
                }
            }
            case "reviewing" -> {
                int active = Math.min(Math.max(stage, 0), s.length);
                for (int i = 0; i < active; i++) {
                    s[i] = "done";
                }
                if (active < s.length) {
                    s[active] = "active";
                }
            }
            default -> { /* all pending */ }
        }
        return List.of(s);
    }
}
