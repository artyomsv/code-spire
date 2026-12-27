package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.work.ResumeOptions.Choice;
import java.util.List;

/** What a resume choice keeps, removes and starts, as short facts a person can compare. One fact for each aspect. */
public final class ResumeEffects {
    public enum Aspect { PLAN, STEPS, PULL_REQUEST, NEXT }

    public enum Kind { KEEP, REMOVE, NEXT }

    enum PullRequest { NONE, OPEN, CLOSED }

    public record Effect(Aspect aspect, Kind kind, String text) {}

    private ResumeEffects() {}

    static List<Effect> continued(boolean delivered, String next) {
        return List.of(
                new Effect(Aspect.PLAN, Kind.KEEP, "Stay approved"),
                new Effect(Aspect.STEPS, Kind.KEEP, "Stay finished"),
                new Effect(Aspect.PULL_REQUEST, Kind.KEEP, delivered
                        ? "Stays open on the same branch" : "None yet. The new attempt gets its own branch."),
                new Effect(Aspect.NEXT, Kind.NEXT, next));
    }

    static List<Effect> fixed(String kind) {
        return List.of(
                new Effect(Aspect.PLAN, Kind.KEEP, "Stay approved"),
                new Effect(Aspect.STEPS, Kind.KEEP, "Stay finished. Old checkpoints are not used."),
                new Effect(Aspect.PULL_REQUEST, Kind.KEEP, "Stays open on the same branch"),
                new Effect(Aspect.NEXT, Kind.NEXT, "The " + kind + " fix runs again from the current branch tip. It is verified, "
                        + "and pushed only if the branch did not move. Then a new review starts."));
    }

    static List<Effect> restarted(Choice choice, PullRequest state) {
        boolean plan = choice == Choice.BACK_TO_PLAN;
        return List.of(
                plan ? new Effect(Aspect.PLAN, Kind.KEEP, "Texts stay. You approve the plan again.")
                        : new Effect(Aspect.PLAN, Kind.REMOVE, "Discarded, with their approvals"),
                new Effect(Aspect.STEPS, Kind.REMOVE, "Cleared, with their checkpoints"),
                closing(state),
                new Effect(Aspect.NEXT, Kind.NEXT, plan
                        ? "After your approval, step 1 starts on a new branch. Success opens a new pull request."
                        : "A new specification and plan from the current ticket, under the normal approvals. Then a build on a new branch."));
    }

    private static Effect closing(PullRequest state) {
        return switch (state) {
            case NONE -> new Effect(Aspect.PULL_REQUEST, Kind.KEEP, "None to close");
            case OPEN -> new Effect(Aspect.PULL_REQUEST, Kind.REMOVE, "Closed. Its branch and all commits stay.");
            case CLOSED -> new Effect(Aspect.PULL_REQUEST, Kind.KEEP, "Already closed. Its branch and all commits stay.");
        };
    }

    static String next(String phase, boolean decides, boolean needsReview) {
        return switch (phase) {
            case "review" -> decides ? "You decide about the review first. Then the current head gets a new review."
                    : "A new review of the current head";
            case "land" -> (needsReview ? "A new review first. " : "The review of this head stays. ")
                    + "Then you make a new land decision. This does not merge.";
            case "build" -> "Only the interrupted build runs again, then the remaining steps.";
            default -> "This phase cannot continue.";
        };
    }
}
