package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.WorkItemIds;
import dev.codespire.contract.port.PullRequestSink;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkExternalClosure;
import dev.codespire.orchestrator.factory.MachineAccounts;
import dev.codespire.orchestrator.provider.ProviderClients;
import dev.codespire.worksource.WorkIssueRef;
import dev.codespire.worksource.WorkSource;
import dev.codespire.worksource.WorkTicket;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import javax.sql.DataSource;

/** Capture before the remote read. Closure never goes through label admission. */
@ApplicationScoped
class WorkTicketClosure {
    @Inject DataSource dataSource;
    @Inject WorkItemStore store;
    @Inject WorkItemTitles titles;
    @Inject WorkSourceRegistry sources;
    @Inject MachineAccounts accounts;
    @Inject WorkScanWaits waits;
    @Inject ProviderClients clients;
    @Inject WorkItemTransitions transitions;

    enum Origin { DIRECT, SCAN }

    record Binding(WorkSourceRegistry.Source source, long policyRevision, WorkIssueRef issue,
                   String id, long revision, long generation, boolean preparing, UUID recheck, UUID lastOpen) {}

    Binding beforeRead(WorkSourceRegistry.Source source, long policyRevision, WorkIssueRef issue) {
        if (!source.enabled() || issue.type() != source.type() || !source.origin().equals(issue.origin())
                || !source.projectId().equals(issue.projectId())) return null;
        String id = WorkItemIds.of(source.scm(), source.forgeOrigin(), source.repository(), issue);
        try (Connection c = dataSource.getConnection()) {
            return binding(c, new Target(source, policyRevision, issue), id);
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    private record Target(WorkSourceRegistry.Source source, long policyRevision, WorkIssueRef issue) {}

    private static Binding binding(Connection c, Target target, String id) throws SQLException {
        var source = target.source();
        var issue = target.issue();
        try (var ps = c.prepareStatement("""
                SELECT revision,generation,(%s)='preparing',
                       (SELECT token FROM work_closure_recheck r WHERE r.source_id=work_item.source_id
                         AND r.work_item_id=work_item.id AND r.generation=work_item.generation),
                       (SELECT token FROM work_ticket_open_observation WHERE work_item_id=work_item.id)
                  FROM work_item WHERE id=? AND source_id=? AND repository_id=? AND issue_id=? AND NOT left_out
                """.formatted(WorkItemListQuery.LIST_STATUS))) {
            ps.setString(1, id);
            ps.setObject(2, source.id());
            ps.setObject(3, source.repositoryId());
            ps.setString(4, issue.issueId());
            try (var rows = ps.executeQuery()) {
                return rows.next() ? new Binding(source, target.policyRevision(), issue, id, rows.getLong(1), rows.getLong(2),
                        rows.getBoolean(3), rows.getObject(4, UUID.class), rows.getObject(5, UUID.class)) : null;
            }
        }
    }

    public boolean reconcile(Binding seen, WorkSource.Fetch read) {
        return reconcile(seen, read, Origin.DIRECT);
    }

    boolean reconcile(Binding seen, WorkSource.Fetch read, Origin origin) {
        if (seen == null || !seen.source().enabled() || !(read instanceof WorkSource.Fetch.Found found)
                || found.ticket() == null || found.ticket().state() != WorkTicket.State.CLOSED
                || found.ticket().location() == null || !seen.issue().equals(found.ticket().location().ref())) return false;
        recordClose(seen);
        return seen.preparing() ? defer(seen, null) : complete(seen, found.ticket(), origin);
    }

    private void recordClose(Binding seen) {
        if (seen == null) return;
        QuarkusTransaction.joiningExisting().run(() -> {
            try (Connection c = dataSource.getConnection(); var ps = c.prepareStatement("""
                    INSERT INTO work_ticket_close_observation(work_item_id,token)
                    SELECT id,? FROM work_item WHERE id=? AND generation=? AND source_id=?
                    ON CONFLICT (work_item_id) DO UPDATE SET token=excluded.token
                    """)) {
                WorkItemTransitions.lockItem(c, seen.id());
                ps.setObject(1, UUID.randomUUID());
                ps.setString(2, seen.id());
                ps.setLong(3, seen.generation());
                ps.setObject(4, seen.source().id());
                ps.executeUpdate();
            } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        });
    }

    UUID lastClose(String id) {
        try (Connection c = dataSource.getConnection()) {
            return lastClose(c, id);
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    static UUID lastClose(Connection c, String id) throws SQLException {
        try (var ps = c.prepareStatement("SELECT token FROM work_ticket_close_observation WHERE work_item_id=?")) {
            ps.setString(1, id);
            try (var rows = ps.executeQuery()) {
                return rows.next() ? rows.getObject(1, UUID.class) : null;
            }
        }
    }

    // A revision change during the read warrants another look within this generation.
    // Lock the row to serialize with terminal cleanup, after all remote calls.
    private boolean defer(Binding seen, WorkProposalBatch progress) {
        try (Connection c = dataSource.getConnection(); var ps = c.prepareStatement("""
                INSERT INTO work_closure_recheck(source_id,work_item_id,generation,token,proposal_basis,proposals_checked)
                SELECT source_id,id,generation,?,?,? FROM work_item
                 WHERE source_id=? AND id=? AND generation=? AND NOT left_out
                   AND workflow_status NOT IN ('completed','retired','not_eligible','ignored')
                 FOR UPDATE
                ON CONFLICT (source_id,work_item_id,generation) DO UPDATE SET token=excluded.token,
                    proposal_basis=excluded.proposal_basis, proposals_checked=excluded.proposals_checked
                """)) {
            ps.setObject(1, UUID.randomUUID());
            ps.setString(2, progress == null ? null : progress.basis());
            ps.setInt(3, progress == null ? 0 : progress.checked());
            ps.setObject(4, seen.source().id());
            ps.setString(5, seen.id());
            ps.setLong(6, seen.generation());
            ps.executeUpdate();
            return false;
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    void reopened(Binding seen) {
        if (seen == null) return;
        QuarkusTransaction.joiningExisting().run(() -> {
            try (Connection c = dataSource.getConnection(); var ps = c.prepareStatement("""
                    INSERT INTO work_ticket_open_observation(work_item_id,token)
                    SELECT id,? FROM work_item WHERE id=? AND generation=? AND source_id=?
                    ON CONFLICT (work_item_id) DO UPDATE SET token=excluded.token
                    """)) {
                WorkItemTransitions.lockItem(c, seen.id());
                ps.setObject(1, UUID.randomUUID());
                ps.setString(2, seen.id());
                ps.setLong(3, seen.generation());
                ps.setObject(4, seen.source().id());
                if (ps.executeUpdate() != 0 && seen.recheck() != null) forget(c, seen);
            } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        });
    }

    private static void forget(Connection c, Binding seen) throws SQLException {
        try (var ps = c.prepareStatement("""
                DELETE FROM work_closure_recheck WHERE source_id=? AND work_item_id=? AND generation=? AND token=?
                """)) {
            ps.setObject(1, seen.source().id());
            ps.setString(2, seen.id());
            ps.setLong(3, seen.generation());
            ps.setObject(4, seen.recheck());
            ps.executeUpdate();
        }
    }

    private boolean complete(Binding seen, WorkTicket ticket, Origin origin) {
        var history = store.history(seen.id());
        if (history.size() != seen.revision() || history.isEmpty()) return defer(seen, null);
        var facts = WorkItemTransitions.facts(history);
        if (WorkExternalClosure.decide(facts).isEmpty()) return defer(seen, null);
        var pulls = deliveries(facts);
        if (pulls == null) return defer(seen, null);
        if (origin == Origin.SCAN && pulls.size() > WorkProposalBatch.limit(seen.source())) {
            // Let discovery advance. Only a targeted retry may start a multi-window check.
            if (seen.recheck() == null) return defer(seen, null);
            WorkProposalBatch batch;
            try (Connection c = dataSource.getConnection()) {
                batch = WorkProposalBatch.next(c, seen, pulls);
            } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
            if (!closedUnmerged(seen.source(), batch.pulls(), origin)) return defer(seen, null);
            if (!batch.last()) return defer(seen, batch);
        } else if (!pulls.isEmpty() && !closedUnmerged(seen.source(), pulls, origin)) return defer(seen, null);
        if (QuarkusTransaction.joiningExisting().call(() -> commit(seen, pulls, ticket))) return true;
        return defer(seen, null);
    }

    /** Null when any delivery is open, merged or unconfirmed. Read before taking database locks. */
    Map<Long, String> confirmedDeliveries(WorkSourceRegistry.Source source, List<WorkItemEvent> facts) {
        var pulls = deliveries(facts);
        return pulls != null && (pulls.isEmpty() || closedUnmerged(source, pulls, Origin.DIRECT)) ? pulls : null;
    }

    // A new build can clear the execution. A stopped proposal can acquire its number after Stop.
    static Map<Long, String> deliveries(List<WorkItemEvent> facts) {
        Map<Long, String> pulls = new TreeMap<>();
        for (var fact : facts) {
            var execution = fact.progress().execution();
            if (execution == null || execution.pullRequest() == null) continue;
            var pull = execution.pullRequest();
            String prior = pulls.putIfAbsent(pull.number(), pull.url());
            if (prior != null && !prior.equals(pull.url())) return null;
        }
        return pulls;
    }

    @Transactional(Transactional.TxType.NOT_SUPPORTED)
    boolean closedUnmerged(WorkSourceRegistry.Source source, Map<Long, String> pulls, Origin origin) {
        try {
            var account = accounts.resolve(source.repositoryId()).orElseThrow();
            var sink = clients.pullRequestSink(account);
            for (var pull : pulls.entrySet()) {
                if (origin == Origin.SCAN) waits.proposal(source, account);
                var result = sink.readProposal(source.repository(), pull.getKey()).orElseThrow();
                if (result.state() != PullRequestSink.ProposalState.CLOSED || result.commit() != null
                        || result.ref().number() != pull.getKey() || !pull.getValue().equals(result.ref().url())) return false;
            }
            return true;
        } catch (WorkScanWaits.Paused paused) {
            throw paused;
        } catch (RuntimeException unavailable) {
            var retry = WorkRateWait.retryAtOf(unavailable);
            if (origin == Origin.SCAN && retry != null) {
                waits.rateLimited(source, retry);
                throw new WorkScanWaits.Paused();
            }
            return false;
        }
    }

    private boolean commit(Binding seen, Map<Long, String> confirmed, WorkTicket ticket) {
        try (Connection c = dataSource.getConnection()) {
            if (!transitions.current(c, seen.source(), seen.policyRevision())) return false;
            WorkItemTransitions.lockItem(c, seen.id());
            if (!seen.equals(binding(c, new Target(seen.source(), seen.policyRevision(), seen.issue()), seen.id()))) return false;
            var history = store.history(c, seen.id());
            if (history.isEmpty() || history.size() != seen.revision()) return false;
            var facts = WorkItemTransitions.facts(history);
            var item = facts.getLast();
            if (item.generation() != seen.generation() || !item.sourceId().equals(seen.source().id())
                    || !item.repositoryId().equals(seen.source().repositoryId()) || !item.issue().ref().equals(seen.issue()))
                return false;
            var decision = WorkExternalClosure.decide(facts);
            if (decision.isEmpty() || !confirmed.equals(deliveries(facts)) || WorkReadmission.landed(history, item)
                    || !WorkClosureSafety.idle(c, new WorkClosureSafety.Check(seen.source(), facts, confirmed))) return false;
            store.appendDecision(c, history, decision.orElseThrow(
                    () -> new IllegalStateException("Missing external closure decision for " + seen.id())), "ticket-closed:" + seen.revision());
            // Preserve the display copy under the same account lock without applying a label policy.
            titles.refresh(c, seen.id(), ticket.observedTitle().labelled(ticket.currentLabels()));
            sources.health(seen.source().id(), "healthy");
            return true;
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        catch (IOException failure) { throw new IllegalStateException("Cannot record external ticket closure", failure); }
    }
}
