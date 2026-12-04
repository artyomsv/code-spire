package dev.codespire.worker.adapters;

import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.review.ContextContribution;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.ContextRequest;
import dev.codespire.contract.review.ContribStatus;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The CI state read at diff-fetch, contributed as context (review quality increment 6a). */
class CiContextProviderTest {

    private static final RepoRef REPO = new RepoRef("TEST-WS", "TEST-REPO");

    private final CiContextProvider provider = new CiContextProvider();

    @Test
    void contributesTheItemsOnTheRequestUnchanged() {
        List<ContextItem> ci = List.of(
                new ContextItem(ContextItem.CI_CHECKS, "Checks on commit abc123", "- TEST-build: failure", null),
                new ContextItem(ContextItem.INPUT_NOT_READ, "Code scanning alerts", "TEST not read.", null));

        ContextContribution contribution = provider.contribute(request().withCiContext(ci)).toCompletableFuture().join();

        assertEquals(ContribStatus.OK, contribution.status());
        assertEquals(CiContextProvider.SOURCE, contribution.source());
        assertEquals(ci, contribution.items());
    }

    /** A repository with no CI is not a miss: EMPTY, never ERROR. */
    @Test
    void noCiStateIsEmpty() {
        ContextContribution contribution = provider.contribute(request()).toCompletableFuture().join();

        assertEquals(ContribStatus.EMPTY, contribution.status());
        assertTrue(contribution.items().isEmpty());
        assertFalse(provider.supports(request()));
    }

    private static ContextRequest request() {
        return new ContextRequest("TEST-review", REPO, 7, "abc123", Set.of(), Set.of(), ScmType.GITHUB, null);
    }
}
