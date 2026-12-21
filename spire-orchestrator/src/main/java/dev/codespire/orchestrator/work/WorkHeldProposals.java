package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.port.PullRequestSink;
import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.contract.work.*;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.factory.*;
import dev.codespire.orchestrator.provider.*;
import dev.codespire.orchestrator.repository.RepositoryAccounts;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import javax.sql.DataSource;
import java.sql.*;
import java.time.Instant;
import java.util.*;

import dev.codespire.orchestrator.work.WorkDelivery.Effect;

/** A held proposal can only be observed. Record a terminal result before releasing its generation. */
@ApplicationScoped
class WorkHeldProposals {
    @Inject WorkDelivery delivery;
    @Inject WorkItemTransitions transitions;
    @Inject WorkItemStore store;
    @Inject WorkClock clock;
    @Inject EncryptionService encryption;
    @Inject ObjectMapper mapper;
    @Inject MachineAccounts accounts;
    @Inject WorkSourceRegistry sources;
    @Inject ProviderClients clients;

    void observe(Effect effect, WorkItemEvent item, FactoryRunProjection runs) {
        try {
            byte[] stored=encryption.decrypt(effect.request(),"work-delivery-request:"+effect.attempt());
            PullRequestSink.Proposal proposal;
            // A land fix's row holds the pull request its push updated; a row is proposing only after that push, so there
            // is nothing left to find. A proposal's row holds the request it sent.
            if(!mapper.readTree(stored).has("headBranch"))proposal=PullRequestSink.Proposal.open(mapper.readValue(stored,PullRequestRef.class));
            else {
                var account=accounts.resolve(item.repositoryId()).orElseThrow();
                var source=sources.get(item.sourceId()).orElseThrow();
                var request=mapper.readValue(stored,PullRequestSink.NewPullRequest.class);
                // The write was already claimed before takeover. Recovery may only read its outcome.
                var sink = clients.pullRequestSink(account);
                proposal = WorkItemStop.byOperator(item)
                        ? sink.recoverProposal(source.repository(), request).orElseThrow()
                        : sink.findByHead(source.repository(), request.headBranch(), request.baseBranch())
                                .map(PullRequestSink.Proposal::open).orElseThrow();
                runs.pullRequestOpened(effect.run(), proposal.ref().number(), proposal.ref().url());
            }
            record(effect, proposal);
        }catch(RuntimeException | java.io.IOException unavailable) { /* The next sweep only re-reads. */ }
    }

    void record(Effect effect, PullRequestSink.Proposal proposal) {
        transitions.underLock(effect.item(), (c, history, current) -> {
            Effect claimed = WorkDelivery.read(c, effect.attempt(), true);
            if (claimed == null || !"proposing".equals(claimed.state()) || current.generation() != effect.generation()
                    || !WorkDelivery.HELD.contains(current.workflowStatus()))
                return new WorkItemTransitions.Outcome(409, "work_item_changed", current);
            var execution = current.progress().execution();
            if (execution == null || !effect.run().equals(execution.runId()))
                return new WorkItemTransitions.Outcome(409, "work_item_changed", current);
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
