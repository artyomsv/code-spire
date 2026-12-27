package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.port.PullRequestSink;
import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.contract.work.*;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.factory.*;
import dev.codespire.orchestrator.provider.*;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.*;
import java.util.*;

import dev.codespire.orchestrator.work.WorkDelivery.Effect;

/** A held proposal can only be observed. Record a terminal result before releasing its generation. */
@ApplicationScoped
class WorkHeldProposals {
    @Inject WorkDelivery delivery;
    @Inject WorkDeliveryHistory deliveries;
    @Inject WorkItemTransitions transitions;
    @Inject WorkItemStore store;
    @Inject WorkClock clock;
    @Inject EncryptionService encryption;
    @Inject ObjectMapper mapper;
    @Inject MachineAccounts accounts;
    @Inject WorkSourceRegistry sources;
    @Inject ProviderClients clients;

    /** A creation response identifies the proposal but may already predate a close or merge. */
    void linkAndObserve(Effect effect, PullRequestRef ref) {
        var linked = guarded(effect, (c, history, current) -> {
            var execution = current.progress().execution();
            if (execution.pullRequest() != null)
                return new WorkItemTransitions.Outcome(409, "already_linked", current);
            var next = WorkItemLifecycle.state(current, current.workflowStatus(), current.reason(),
                    "PUBLICATION_LINKED", current.gate(), current.progress().withExecution(execution.delivered(ref)));
            store.appendDecision(c, history, next, "held-proposal-link:" + effect.attempt());
            return new WorkItemTransitions.Outcome(200, "publication_linked", next);
        });
        if (linked.status() == 200) observeLinked(effect, linked.item(), ref);
    }

    private void observeLinked(Effect effect, WorkItemEvent item, PullRequestRef ref) {
        try {
            var account = accounts.resolve(item.repositoryId()).orElseThrow();
            var source = sources.get(item.sourceId()).orElseThrow();
            clients.pullRequestSink(account).readProposal(source.repository(), ref.number())
                    .filter(proposal -> proposal.ref().number() == ref.number())
                    .ifPresent(proposal -> record(effect, proposal, false));
        } catch (RuntimeException unavailable) { /* Keep proposing and retry this number on the next sweep. */ }
    }

    void observe(Effect effect, WorkItemEvent item, FactoryRunProjection runs) {
        try {
            byte[] stored=encryption.decrypt(effect.request(),"work-delivery-request:"+effect.attempt());
            PullRequestSink.Proposal proposal;
            // A land fix's row holds the pull request its push updated; a row is proposing only after that push, so there
            // is nothing left to find. A proposal's row holds the request it sent.
            boolean byBranch = mapper.readTree(stored).has("headBranch");
            if(!byBranch)proposal=PullRequestSink.Proposal.open(mapper.readValue(stored,PullRequestRef.class));
            else {
                var execution = item.progress().execution();
                if (execution != null && execution.pullRequest() != null) {
                    observeLinked(effect, item, execution.pullRequest());
                    return;
                }
                var account=accounts.resolve(item.repositoryId()).orElseThrow();
                var source=sources.get(item.sourceId()).orElseThrow();
                var request=mapper.readValue(stored,PullRequestSink.NewPullRequest.class);
                // The write was already claimed before takeover. Recovery may only read its outcome.
                var sink = clients.pullRequestSink(account);
                proposal = WorkItemStop.byOperator(item)
                        ? sink.recoverProposal(source.repository(), request).orElseThrow()
                        : sink.findByHead(source.repository(), request.headBranch(), request.baseBranch())
                                .map(PullRequestSink.Proposal::open).orElseThrow();
                if (deliveries.replaced(effect, proposal.ref())) return;
                runs.pullRequestOpened(effect.run(), proposal.ref().number(), proposal.ref().url());
            }
            record(effect, proposal, byBranch);
        }catch(RuntimeException | java.io.IOException unavailable) { /* The next sweep only re-reads. */ }
    }

    private WorkItemTransitions.Outcome guarded(Effect effect, WorkItemTransitions.Locked body) {
        return transitions.underLock(effect.item(), (c, history, current) -> {
            WorkDelivery.lockItemRow(c, effect.item());
            Effect claimed = WorkDelivery.read(c, effect.attempt(), true);
            if (claimed == null || !"proposing".equals(claimed.state()) || current.generation() != effect.generation()
                    || !WorkDelivery.HELD.contains(current.workflowStatus()))
                return new WorkItemTransitions.Outcome(409, "work_item_changed", current);
            var execution = current.progress().execution();
            if (execution == null || !effect.run().equals(execution.runId()))
                return new WorkItemTransitions.Outcome(409, "work_item_changed", current);
            return body.apply(c, history, current);
        });
    }

    private void record(Effect effect, PullRequestSink.Proposal proposal, boolean byBranch) {
        guarded(effect, (c, history, current) -> {
            var execution = current.progress().execution();
            // A concurrent response may have linked a number while branch recovery was reading.
            if (execution.pullRequest() != null && (byBranch || execution.pullRequest().number() != proposal.ref().number()))
                return new WorkItemTransitions.Outcome(409, "proposal_changed", current);
            var observed = WorkItemLifecycle.state(current, current.workflowStatus(), current.reason(),
                    "PUBLICATION_OBSERVED", current.gate(), current.progress().withExecution(execution.delivered(proposal.ref())));
            var next = switch (proposal.state()) {
                case OPEN -> observed;
                case CLOSED -> observed.withMilestone("PULL_REQUEST_CLOSED");
                case MERGED -> WorkItemLifecycle.landed(observed, new WorkLanding(proposal.ref(), proposal.commit(),
                        WorkLanding.UNKNOWN_METHOD, proposal.merger(), clock.now()));
            };
            store.appendDecision(c, history, next, "held-proposal:" + effect.attempt());
            delivery.state(effect, "delivered", "stopped".equals(current.workflowStatus())
                    ? "publication_observed_after_stop" : "publication_observed_after_takeover");
            return new WorkItemTransitions.Outcome(200, "publication_observed", current);
        });
    }

}
