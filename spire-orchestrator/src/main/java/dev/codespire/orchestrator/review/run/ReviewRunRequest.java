package dev.codespire.orchestrator.review.run;

import dev.codespire.contract.review.HarnessReviewInputs;
import dev.codespire.contract.review.ReviewRunBinding;
import dev.codespire.orchestrator.factory.RunFunding;

import java.util.UUID;

/**
 * What a caller asks of {@link ReviewRunDispatch}: the repository, the review call, how it is paid and the prompt. The
 * dispatch reads the rest (the pull request's branch and head, the reviewer account) itself. {@code inputs} are the files
 * the agent reads at {@code /inputs} (harness reviews, step 6). {@code wallClockSeconds} is the run's bound, scaled
 * with the change (review quality increment 6c); 0 takes the configured base.
 */
public record ReviewRunRequest(UUID repositoryId, ReviewRunBinding binding, RunFunding.Choice choice, String prompt,
                               HarnessReviewInputs inputs, long wallClockSeconds) {

    /** At the configured base wall clock: a reply run, and every request before 6c. */
    public ReviewRunRequest(UUID repositoryId, ReviewRunBinding binding, RunFunding.Choice choice, String prompt,
                            HarnessReviewInputs inputs) {
        this(repositoryId, binding, choice, prompt, inputs, 0);
    }
}
