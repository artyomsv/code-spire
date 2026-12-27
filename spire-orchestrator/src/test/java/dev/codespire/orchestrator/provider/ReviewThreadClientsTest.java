package dev.codespire.orchestrator.provider;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Who may answer a review thread. The next review reads a resolve by the factory account as a decline (artyomsv/code-spire#655). */
class ReviewThreadClientsTest {
    private static final RepoRef REPO = new RepoRef("TEST-owner", "TEST-repo");
    private final ReviewThreadClients clients = newClients();

    private static ReviewThreadClients newClients() {
        ReviewThreadClients created = new ReviewThreadClients();
        created.mapper = new ObjectMapper();
        return created;
    }

    private static ScmProvider provider(String type, ProviderRole role) {
        return new ScmProvider(UUID.randomUUID(), "TEST-bot", type, "https://forge.example.test", "bearer",
                null, "TEST-secret", "900123", true, List.of(), "TEST-bot", "INTERACTIVE", role);
    }

    @Test
    void onlyTheReviewerAccountAnswers() {
        assertTrue(clients.of(provider("github", ProviderRole.REVIEWER), REPO, 901).isPresent());
        for (ProviderRole other : List.of(ProviderRole.FACTORY, ProviderRole.CONTEXT)) {
            assertThrows(IllegalArgumentException.class, () -> clients.of(provider("github", other), REPO, 901));
        }
    }

    @Test
    void aForgeThatCannotLandHasNone() {
        assertEquals(List.of(false, false), List.of("gitlab", "bitbucket-cloud").stream()
                .map(type -> clients.of(provider(type, ProviderRole.REVIEWER), REPO, 901).isPresent()).toList());
    }
}
