package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.work.ResumeOptions.Choice;
import java.util.List;

/** What a resume choice keeps, removes and starts, as short facts a person can compare. One fact for each aspect. */
public final class ResumeEffects {
    public enum Aspect { PLAN, STEPS, PULL_REQUEST, NEXT }

    public enum Kind { KEEP, REMOVE, NEXT }

    enum PullRequest { NONE, OPEN, CLOSED }

    /** What Continue starts. */
    enum Start {
        REVIEW("A new review of the current head"),
        REVIEW_DECISION("You decide about the review first. Then the current head gets a new review."),
        REVIEW_THEN_LAND("A new review first. Then you make a new land decision. This does not merge."),
        LAND_DECISION("The review of this head stays. You make a new land decision. This does not merge."),
        BUILD("Only the interrupted build runs again, then the remaining steps."),
        NOTHING("This phase cannot continue.");

        private final String text;

        Start(String text) {
            this.text = text;
        }
    }

    public record Effect(Aspect aspect, Kind kind, String text) {}

    private ResumeEffects() {}

    static List<Effect> continued(PullRequest state, Start start) {
        return List.of(
                new Effect(Aspect.PLAN, Kind.KEEP, "Stay approved"),
                new Effect(Aspect.STEPS, Kind.KEEP, "Stay finished. Usable checkpoints are kept."),
                new Effect(Aspect.PULL_REQUEST, Kind.KEEP, switch (state) {
                    case NONE -> "None yet. The new attempt gets its own branch.";
                    case OPEN -> "Stays open on the same branch";
                    case CLOSED -> "Already closed";
                }),
                new Effect(Aspect.NEXT, Kind.NEXT, start.text));
    }

    static List<Effect> fixed(String kind, PullRequest state) {
        return List.of(
                new Effect(Aspect.PLAN, Kind.KEEP, "Stay approved"),
                new Effect(Aspect.STEPS, Kind.KEEP, "Stay finished. Old checkpoints are not used."),
                new Effect(Aspect.PULL_REQUEST, Kind.KEEP,
                        state == PullRequest.CLOSED ? "Already closed" : "Stays open on the same branch"),
                new Effect(Aspect.NEXT, Kind.NEXT, "The " + kind + " fix runs again with its original targets, from the current "
                        + "branch tip. It is verified, and pushed only if the branch did not move. Then a new review starts."));
    }

    static List<Effect> restarted(Choice choice, PullRequest state) {
        boolean isPlanKept = choice == Choice.BACK_TO_PLAN;
        return List.of(
                isPlanKept ? new Effect(Aspect.PLAN, Kind.KEEP, "Texts stay. You approve the plan again.")
                        : new Effect(Aspect.PLAN, Kind.REMOVE, "Discarded, with their approvals"),
                new Effect(Aspect.STEPS, Kind.REMOVE, "Cleared, with their checkpoints"),
                closing(state),
                new Effect(Aspect.NEXT, Kind.NEXT, isPlanKept
                        ? "After your approval, step 1 starts on a new branch. Success opens a new pull request."
                        : "A new specification and plan from the current ticket, under the normal approvals. "
                                + "Then a build on a new branch. Success opens a new pull request."));
    }

    private static Effect closing(PullRequest state) {
        return switch (state) {
            case NONE -> new Effect(Aspect.PULL_REQUEST, Kind.KEEP, "None to close");
            case OPEN -> new Effect(Aspect.PULL_REQUEST, Kind.REMOVE, "Closed. Its branch and all commits stay.");
            case CLOSED -> new Effect(Aspect.PULL_REQUEST, Kind.KEEP, "Already closed. Its branch and all commits stay.");
        };
    }
}
