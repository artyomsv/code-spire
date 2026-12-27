package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.IntegrationEvent.CloseReason;
import dev.codespire.contract.event.IntegrationEvent.FoundClose;
import dev.codespire.contract.event.IntegrationEvent.PullRequestClosed;
import dev.codespire.contract.event.RepositoryDelivery;
import dev.codespire.contract.event.RepositoryEventKind;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.port.PullRequestLander.PullRequestPhase;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.repository.RepositoryDeliveryEmitter;
import dev.codespire.orchestrator.repository.RepositoryRegistry;
import dev.codespire.orchestrator.repository.RepositoryView;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.util.Optional;
import java.util.UUID;

/**
 * Sends the close that a webhook should have reported (artyomsv/code-spire#777). It ends nothing itself: the event goes
 * where the webhook's goes, with the same key, so it is handled in one line with the pushes and the reopenings of that
 * pull request ({@link PullRequestClose}). A lost event is sent again by the next read that finds the close.
 */
@ApplicationScoped
public class FoundPullRequestCloses {

    private static final Logger LOG = Logger.getLogger(FoundPullRequestCloses.class);

    @Inject
    PullRequestCloseReads reads;

    @Inject
    RepositoryRegistry repositories;

    @Inject
    RepositoryDeliveryEmitter deliveries;

    /** A review before the forge was asked: the last report of its pull request that was handled (0 for none). */
    public record Asked(UUID repositoryId, String reviewId, long lastReport) {
    }

    /** How a pull request ended, or empty while it is open or its phase is not known. */
    public static Optional<CloseReason> reasonOf(PullRequestPhase phase) {
        return switch (phase) {
            case MERGED -> Optional.of(CloseReason.MERGED);
            case CLOSED -> Optional.of(CloseReason.DECLINED);
            case OPEN, UNKNOWN -> Optional.empty();
        };
    }

    /** Call it BEFORE the forge is asked: a report that is handled later makes the answer too old to act on. */
    public Asked before(UUID repositoryId, String reviewId) {
        return new Asked(repositoryId, reviewId,
                reads.find(reviewId).map(PullRequestCloseReads.Row::lastReport).orElse(0L));
    }

    /**
     * The forge says that the pull request ended. Returns when the broker has the event; a failed send throws.
     *
     * @param how how it was found, for the review's history
     */
    public void send(Asked asked, CloseReason reason, String how) {
        Optional<RepositoryView> repository = repositories.get(asked.repositoryId());
        if (repository.isEmpty()) {
            LOG.warnf("review %s: its pull request ended, but its repository is not registered any more", asked.reviewId());
            return;
        }
        RepositoryView view = repository.orElseThrow();
        PullRequestClosed closed = new PullRequestClosed(new RepoRef(view.workspace(), view.slug()),
                ReviewIds.parse(asked.reviewId()).prId(), reason, new FoundClose(asked.lastReport(), how));
        deliveries.send(new RepositoryDelivery(view.id(), null, 0, view.scmType(), view.forgeOrigin(),
                RepositoryEventKind.REVIEWER, deliveryId(asked, reason), closed));
    }

    /** The same for each repeat of one close, and another one after a reopening: a work item takes each id once. */
    private static String deliveryId(Asked asked, CloseReason reason) {
        return "found-close:" + asked.reviewId() + ":" + asked.lastReport() + ":" + reason;
    }
}
