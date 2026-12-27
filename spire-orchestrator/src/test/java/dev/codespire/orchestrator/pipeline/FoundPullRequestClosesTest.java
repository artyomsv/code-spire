package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.EventKeys;
import dev.codespire.contract.event.IntegrationEvent.CloseReason;
import dev.codespire.contract.event.IntegrationEvent.FoundClose;
import dev.codespire.contract.event.IntegrationEvent.PrAction;
import dev.codespire.contract.event.IntegrationEvent.PullRequestClosed;
import dev.codespire.contract.event.IntegrationEvent.PullRequestEventReceived;
import dev.codespire.contract.event.RepositoryDelivery;
import dev.codespire.contract.event.RepositoryEventKind;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.port.PullRequestLander.PullRequestPhase;
import dev.codespire.contract.scm.Author;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.pipeline.FoundPullRequestCloses.Asked;
import dev.codespire.orchestrator.pipeline.PullRequestCloseReads.Row;
import dev.codespire.orchestrator.repository.RepositoryDeliveryEmitter;
import dev.codespire.orchestrator.repository.RepositoryRegistry;
import dev.codespire.orchestrator.repository.RepositoryView;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A found close goes the webhook's way, with what the reader saw before it asked (artyomsv/code-spire#777). */
class FoundPullRequestClosesTest {

    private static final UUID ID = UUID.fromString("00000000-0000-4000-8000-000000000777");
    private static final RepoRef REPO = new RepoRef("TEST-owner", "TEST-repo");
    private static final String REVIEW = ReviewIds.reviewId(REPO, 7);
    private static final String ORIGIN = "https://forge.example.test";

    private final FakeCloseReads reads = new FakeCloseReads();
    private final List<RepositoryDelivery> sent = new ArrayList<>();
    private final FoundPullRequestCloses closes = new FoundPullRequestCloses();
    private boolean registered = true;

    @BeforeEach
    void wire() {
        closes.reads = reads;
        closes.repositories = new RepositoryRegistry() {
            @Override
            public Optional<RepositoryView> get(UUID id) {
                assertEquals(ID, id);
                return registered ? Optional.of(new RepositoryView(ID, "TEST-forge", ORIGIN, REPO.workspace(), REPO.slug(),
                        true, 1, null, null)) : Optional.empty();
            }
        };
        closes.deliveries = new RepositoryDeliveryEmitter() {
            @Override
            public void send(RepositoryDelivery delivery) {
                sent.add(delivery);
            }
        };
    }

    private RepositoryDelivery sentFor(Asked asked) {
        closes.send(asked, CloseReason.MERGED, "TEST-how");
        return sent.getLast();
    }

    @Test
    void theCloseIsSentAsTheReviewersDelivery() {
        reads.row = new Row("OPEN", "reviewing", 41, 0);
        RepositoryDelivery delivery = sentFor(closes.before(ID, REVIEW));
        assertEquals(new RepositoryDelivery(ID, null, 0, "TEST-forge", ORIGIN, RepositoryEventKind.REVIEWER,
                delivery.deliveryId(), new PullRequestClosed(REPO, 7, CloseReason.MERGED, new FoundClose(41, "TEST-how"))),
                delivery);
    }

    /** One line with the pushes and the reopenings: the same key, so the same partition. */
    @Test
    void theCloseHasTheKeyOfThePullRequestsReports() {
        PullRequestEventReceived reopened = new PullRequestEventReceived(REPO, 7, PrAction.OPENED, "TEST", "", "TEST-feature",
                "main", "abc1234", Author.of("TEST-id", "TEST-human", ""), ORIGIN + "/7", "TEST-forge", false);
        assertEquals(EventKeys.of(reopened), EventKeys.of(sentFor(closes.before(ID, REVIEW)).event()));
    }

    /** A work item takes each id once: a repeat is the same close, and one after a reopening is another. */
    @Test
    void aRepeatHasTheSameIdAndANewReportAnother() {
        String first = sentFor(closes.before(ID, REVIEW)).deliveryId();
        assertEquals(first, sentFor(closes.before(ID, REVIEW)).deliveryId());
        reads.row = new Row("OPEN", "reviewing", 2, 0);
        assertNotEquals(first, sentFor(closes.before(ID, REVIEW)).deliveryId());
    }

    @Test
    void aRepositoryThatIsGoneSendsNothing() {
        registered = false;
        closes.send(closes.before(ID, REVIEW), CloseReason.MERGED, "TEST-how");
        assertTrue(sent.isEmpty(), sent.toString());
    }

    @Test
    void onlyAMergeOrACloseIsAnEnd() {
        assertEquals(Optional.of(CloseReason.MERGED), FoundPullRequestCloses.reasonOf(PullRequestPhase.MERGED));
        assertEquals(Optional.of(CloseReason.DECLINED), FoundPullRequestCloses.reasonOf(PullRequestPhase.CLOSED));
        assertEquals(Optional.empty(), FoundPullRequestCloses.reasonOf(PullRequestPhase.OPEN));
        assertEquals(Optional.empty(), FoundPullRequestCloses.reasonOf(PullRequestPhase.UNKNOWN));
    }
}
