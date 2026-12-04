package dev.codespire.worker.adapters;

import dev.codespire.contract.port.ContextProvider;
import dev.codespire.contract.port.FirstLevelOnly;
import dev.codespire.contract.review.ContextContribution;
import dev.codespire.contract.review.ContextRequest;
import dev.codespire.contract.review.ContribStatus;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * Contributes the head commit's CI checks, failed-check log tails, code scanning alerts and the notes on inputs not
 * read (review quality increment 6a). Credential-free for the same reason as {@link RulesContextProvider}: they were
 * read at diff-fetch with the SCM credential, which the aggregator is never given, and arrive on the request.
 */
// FirstLevelOnly: the items ride on the command; run again at level 2 they would be added twice.
public class CiContextProvider implements ContextProvider, FirstLevelOnly {

    public static final String SOURCE = "CI";

    @Override
    public String source() {
        return SOURCE;
    }

    @Override
    public boolean supports(ContextRequest request) {
        return !request.ciContext().isEmpty();
    }

    @Override
    public CompletionStage<ContextContribution> contribute(ContextRequest request) {
        if (!supports(request)) {
            // EMPTY, not ERROR: a repository with no CI, or a forge that cannot read it, is not a miss.
            return CompletableFuture.completedFuture(new ContextContribution(SOURCE, ContribStatus.EMPTY, List.of(), 0));
        }
        return CompletableFuture.completedFuture(
                new ContextContribution(SOURCE, ContribStatus.OK, request.ciContext(), 0));
    }
}
