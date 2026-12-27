package dev.codespire.orchestrator.repository;

import dev.codespire.contract.event.IntegrationEvent;
import dev.codespire.contract.event.IntegrationEvent.CloseReason;
import dev.codespire.contract.event.IntegrationEvent.FoundClose;
import dev.codespire.contract.event.IntegrationEvent.PullRequestClosed;
import dev.codespire.contract.event.RepositoryDelivery;
import dev.codespire.contract.event.RepositoryEventKind;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.pipeline.IntegrationSaga;
import dev.codespire.orchestrator.pipeline.PullRequestClose;
import dev.codespire.orchestrator.work.WorkPullRequestWatch;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** A work item hears a found close as it hears the webhook's, and not one that came too late (artyomsv/code-spire#777). */
class RepositoryIngressFoundCloseTest {

    private static final UUID ID = UUID.fromString("00000000-0000-4000-8000-000000000777");
    private static final RepoRef REPO = new RepoRef("TEST-owner", "TEST-repo");
    private static final String ORIGIN = "https://forge.example.test";
    private static final PullRequestClosed FOUND =
            new PullRequestClosed(REPO, 7, CloseReason.DECLINED, new FoundClose(1, "TEST-how"));

    private final List<String> heard = new ArrayList<>();
    private boolean late;

    private void deliver(PullRequestClosed closed) {
        RepositoryIngressConsumer consumer = new RepositoryIngressConsumer();
        consumer.repositories = new RepositoryRegistry() {
            @Override
            public Optional<RepositoryView> find(String type, String origin, String workspace, String slug) {
                return Optional.of(new RepositoryView(ID, type, origin, workspace, slug, true, 1, null, null));
            }
        };
        consumer.reviews = new IntegrationSaga() {
            @Override
            public void onRepository(IntegrationEvent event, UUID repository) {
                heard.add("review");
            }
        };
        consumer.closes = new PullRequestClose() {
            @Override
            public boolean isLate(PullRequestClosed event) {
                return late;
            }
        };
        consumer.workPullRequests = new WorkPullRequestWatch() {
            @Override
            public void reviewerClosed(UUID repository, PullRequestClosed event, String delivery) {
                heard.add("item " + delivery);
            }
        };
        consumer.accept(new RepositoryDelivery(ID, null, 0, "TEST-forge", ORIGIN, RepositoryEventKind.REVIEWER,
                "TEST-delivery", closed));
    }

    @Test
    void aFoundCloseReachesTheWorkItem() {
        deliver(FOUND);
        assertEquals(List.of("review", "item TEST-delivery"), heard);
    }

    /** The item's close does not read the pull request again, so it would stop the item of a reopened one. */
    @Test
    void aLateCloseDoesNot() {
        late = true;
        deliver(FOUND);
        assertEquals(List.of("review"), heard);
    }
}
