package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.CheckImage;
import dev.codespire.contract.work.ToolBlock;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPreparation;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jboss.logging.Logger;

/**
 * The readable copy of a prepared task on its ticket. It is an EFFECT, not a write here: the outbox owns the tracker's
 * client, the retry and the uncertain-write recovery, and a comment that fails must never undo a registration that
 * succeeded.
 */
@ApplicationScoped
public class WorkPreparationComments {
    private static final Logger LOG = Logger.getLogger(WorkPreparationComments.class);

    @Inject WorkItemStore store;
    @Inject WorkSourceEffects effects;
    @Inject WorkClock clock;

    void enqueue(String id) {
        // ONE snapshot: the text and the revision it is enqueued against come from the same read, so
        // they cannot describe different preparations. Taking them from two reads let a replacement
        // between the two put the earlier preparation's words under the later one's authority.
        List<EventEnvelope> history = store.history(id);
        if (history.isEmpty()) return;
        WorkItemEvent prepared = (WorkItemEvent) history.getLast().payload();
        if (prepared.preparation() == null) return;
        WorkInvitation invitation = WorkGateCommand.invitation(prepared.gate(),
                UntrustedText.Markup.of(prepared.issue().ref().type()), clock.now());
        WorkSourceEffects.Intent comment = new WorkSourceEffects.Intent(WorkSourceEffects.Kind.COMMENT, text(prepared.preparation()), invitation);
        try { effects.enqueue(new WorkSourceEffects.PhaseRow(UUID.randomUUID(), id, history.size(), comment)); }
        catch (RuntimeException failure) {
            // The preparation stands. A missing comment is worth a log line, not an undone registration.
            LOG.warnf("work item %s was prepared but its tracker comment could not be queued (%s)",
                    id, failure.getClass().getSimpleName());
        }
    }

    static String text(WorkPreparation winner) {
        return "Prepared by the factory from this ticket.\n\n"
                + "- Specification digest: `" + winner.specification().sha256() + "`\n"
                + "- Plan: one step, built from " + winner.harness() + " on " + winner.model()
                + (winner.toolchain() == null ? "" : " in the agent image " + winner.toolchain()) + "\n"
                + tools(winner.checkImages())
                + "- Starts from `" + winner.baseBranch() + "` at `" + winner.baseCommit() + "`\n\n"
                + "Editing this ticket does not change what was prepared; prepare it again to pick up an edit."
                + WorkDraftComments.internet(winner.agentInternet());
    }

    /** The approval covers them, as it covers the agent image. */
    private static String tools(List<CheckImage> images) {
        String ids = images.stream().flatMap(image -> image.blocks().stream()).map(ToolBlock::id).distinct().sorted()
                .collect(Collectors.joining("`, `"));
        return ids.isEmpty() ? "" : "- Tools of the checks: `" + ids + "`\n";
    }
}
