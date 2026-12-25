package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.port.PullRequestCloser.State;
import dev.codespire.contract.port.PullRequestCloser.Target;
import dev.codespire.contract.port.PullRequestCloser;
import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.provider.ProviderClients;
import dev.codespire.orchestrator.provider.ProviderRole;
import dev.codespire.orchestrator.provider.ScmProvider;
import dev.codespire.orchestrator.repository.RepositoryAccounts;
import dev.codespire.orchestrator.work.ResumeOptions.Choice;
import dev.codespire.orchestrator.work.WorkItemTransitions.Outcome;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import javax.sql.DataSource;

/** Only the inserting command gets a send. Even after a crash, another command can only reconcile. */
@ApplicationScoped
class WorkRestartClosure {
    @Inject RepositoryAccounts accounts;
    @Inject WorkResumeLocks locks;
    @Inject ProviderClients clients;
    @Inject WorkPreparationSweep branches;
    @Inject EncryptionService encryption;
    @Inject DataSource dataSource;

    record Pending(Choice choice, String target, String state) {}
    record Evidence(Target target, String digest, State state, Pending pending, String refusal) {
        String closeState() {
            if (pending == null) return null;
            if (confirmed()) return "closed";
            return state == State.OPEN && pending.target().equals(digest)
                    && "restart_close_uncertain".equals(refusal) ? "uncertain" : "unverified";
        }

        boolean confirmed() {
            return refusal == null && pending != null && state == State.CLOSED && pending.target().equals(digest);
        }
    }

    static Pending pending(Connection c, String id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT choice,target_digest,state FROM work_restart_close WHERE work_item_id=? AND state <> 'applied'
                """)) {
            ps.setString(1, id);
            try (ResultSet rows = ps.executeQuery()) {
                return rows.next() ? new Pending(Choice.valueOf(rows.getString(1)), rows.getString(2), rows.getString(3)) : null;
            }
        }
    }

    PullRequestCloser client(WorkItemEvent item) {
        ScmProvider account = accounts.resolve(item.repositoryId(), ProviderRole.FACTORY).orElseThrow();
        if (!account.botAccountId().equals(item.control().factoryActor())
                || !(clients.pullRequestSink(account) instanceof PullRequestCloser closer))
            throw new IllegalStateException("Factory ownership unavailable");
        return closer;
    }

    Evidence inspect(WorkItemEvent item, WorkSourceRegistry.Source source, ResumeTargets.Targets targets) {
        Pending held;
        try (Connection c = dataSource.getConnection()) {
            held = pending(c, item.workItemId());
        } catch (SQLException failure) {
            throw WorkSourceRegistry.database(failure);
        }
        PullRequestRef pull = targets.pullRequest();
        if (pull == null) return new Evidence(null, null, null, held, null);
        if (!WorkLandReads.owned(item, source) || item.control().branch().equals(targets.configuredBase().name()))
            return new Evidence(null, null, null, held, "restart_ownership_unconfirmed");
        try {
            Target target = new Target(source.repository(), pull.number(), pull.url(), item.control().factoryActor(),
                    item.control().branch(), item.preparation().baseBranch(), targets.workBranch().head());
            String digest = WorkPreparation.digest(String.join("\0", item.repositoryId().toString(), source.forgeOrigin(),
                    source.scm().name(), target.repository().full(), Long.toString(target.number()), target.url(),
                    target.author(), target.branch(), target.base(), target.head()));
            State state = client(item).inspect(target);
            if (targets.pullRequestState() != null && state != State.MERGED
                    && !state.name().equalsIgnoreCase(targets.pullRequestState()))
                return new Evidence(target, digest, state, held, "resume_preview_changed");
            String refusal = switch (state) {
                case MERGED -> "readmission_landed";
                case OPEN -> held == null ? null : "restart_close_uncertain";
                case CLOSED -> held != null && held.target().equals(digest) ? null : "pull_request_not_open";
            };
            return new Evidence(target, digest, state, held, refusal);
        } catch (RuntimeException unavailable) {
            return new Evidence(null, null, null, held, "restart_ownership_unconfirmed");
        }
    }

    static String competing(Connection c, WorkItemEvent item, Target target) throws SQLException {
        String review = ReviewIds.reviewId(target.repository(), target.number());
        if (WorkReviewFixRows.manualFixLive(c, review) || WorkReviewFixRows.fixHeld(c, review))
            return "competing_fix";
        if (!published(c, item, target)) return "restart_ownership_unconfirmed";
        if (WorkLandReads.pendingMerge(c, item)) return "readmission_merge_unconfirmed";
        return effects(c, item, target);
    }

    private static boolean published(Connection c, WorkItemEvent item, Target target) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT 1 FROM factory_run WHERE work_item_id=? AND run_id=? AND workspace=? AND slug=?
                  AND branch=? AND pushed_ref='refs/heads/' || branch AND status='succeeded'
                  AND EXISTS (SELECT 1 FROM factory_run original
                              JOIN work_delivery_effect d ON d.run_id=original.run_id
                              WHERE d.work_item_id=? AND d.generation=? AND d.state='delivered'
                                AND original.branch=? AND original.base_branch=? AND original.pr_number=? AND original.pr_url=?)
                """)) {
            ps.setString(1, item.workItemId());
            ps.setString(2, item.progress().execution().runId());
            ps.setString(3, target.repository().workspace());
            ps.setString(4, target.repository().slug());
            ps.setString(5, target.branch());
            ps.setString(6, item.workItemId());
            ps.setLong(7, item.generation());
            ps.setString(8, target.branch());
            ps.setString(9, target.base());
            ps.setLong(10, target.number());
            ps.setString(11, target.url());
            try (ResultSet rows = ps.executeQuery()) {
                return rows.next();
            }
        }
    }

    // A fixing row remains forever. WorkPlanRestart.publicationRefusal fences the active
    // repair from item history at preview, reservation and reconciliation.
    private static String effects(Connection c, WorkItemEvent item, Target target) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT 1 FROM work_land_effect WHERE work_item_id=? AND generation=?
                  AND state IN ('pending','checking','waiting_checks','merging','uncertain','merged','cleaning')
                UNION ALL SELECT 1 FROM work_restart_close WHERE repository_id=? AND pr_number=?
                  AND (work_item_id<>? OR generation<>?)
                """)) {
            ps.setString(1, item.workItemId());
            ps.setLong(2, item.generation());
            ps.setObject(3, item.repositoryId());
            ps.setLong(4, target.number());
            ps.setString(5, item.workItemId());
            ps.setLong(6, item.generation());
            try (ResultSet rows = ps.executeQuery()) {
                return rows.next() ? "restart_effect_pending" : null;
            }
        }
    }

    /** Under the item lock and the same review lock as manual fixes. */
    Outcome reserve(Connection c, WorkItemEvent item, WorkResumeDecision command) throws SQLException {
        Evidence evidence = command.checked().closure();
        Pending held = pending(c, item.workItemId());
        if (!Objects.equals(held, evidence.pending())) return new Outcome(409, "resume_preview_changed", item);
        WorkItemControl.ResumeRequest request = command.request();
        if (request.choice() == Choice.CONTINUE || command.checked().preview().targets().pullRequest() == null)
            return held == null ? null : new Outcome(409, "restart_close_pending", item);
        Target target = evidence.target();
        if (target == null || !WorkLandReads.owned(item, command.checked().observation().source()))
            return new Outcome(409, "restart_ownership_unconfirmed", item);
        String review = ReviewIds.reviewId(target.repository(), target.number());
        WorkReviewFixRows.lock(c, review);
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT p.bot_account_id FROM repository_account a JOIN scm_provider p ON p.id=a.account_id
                 WHERE a.repository_id=? AND a.role='FACTORY' AND p.enabled FOR SHARE OF p
                """)) {
            ps.setObject(1, item.repositoryId());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || !target.author().equals(rs.getString(1)))
                    return new Outcome(409, "restart_ownership_unconfirmed", item);
            }
        }
        String conflict = competing(c, item, target);
        if (conflict != null) return new Outcome(409, conflict, item);
        if (held != null) return evidence.confirmed() && held.choice() == request.choice()
                ? null : new Outcome(409, "restart_close_pending", item);
        if (evidence.state() != State.OPEN) return new Outcome(409, "pull_request_not_open", item);
        return insert(c, item, command);
    }

    private Outcome insert(Connection c, WorkItemEvent item, WorkResumeDecision command) throws SQLException {
        Evidence evidence = command.checked().closure();
        Target target = evidence.target();
        WorkItemControl.ResumeRequest request = command.request();
        String review = ReviewIds.reviewId(target.repository(), target.number());
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO work_restart_close(work_item_id,generation,revision,repository_id,review_id,pr_number,
                    target_digest,source_branch,target_branch,head,choice,binding,requested_by,note,state)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,'sending') ON CONFLICT DO NOTHING
                """)) {
            ps.setString(1, item.workItemId());
            ps.setLong(2, item.generation());
            ps.setLong(3, request.expectedRevision());
            ps.setObject(4, item.repositoryId());
            ps.setString(5, review);
            ps.setLong(6, target.number());
            ps.setString(7, evidence.digest());
            ps.setString(8, target.branch());
            ps.setString(9, target.base());
            ps.setString(10, target.head());
            ps.setString(11, request.choice().name());
            ps.setString(12, request.binding());
            ps.setString(13, command.subject());
            ps.setBytes(14, encryption.encrypt(request.note().getBytes(StandardCharsets.UTF_8),
                    "restart-close:" + item.workItemId() + ":" + item.generation()));
            if (ps.executeUpdate() != 1) return new Outcome(409, "restart_close_pending", item);
        }
        return new Outcome(202, "restart_close_reserved", item);
    }

    /** A second delivery of the same intent cannot take the send, even if the first caller is paused.
     * Recheck the item after the branch read. Release the locks before the adapter inspects and closes. */
    private boolean claim(WorkItemEvent reserved, WorkResumePreview.Checked before) {
        Outcome result = locks.run(reserved.workItemId(), before, (c, history, item) -> {
            Target target = before.closure().target();
            if (!history.getLast().eventId().equals(before.eventId()) || !item.equals(reserved))
                return new Outcome(409, "resume_preview_changed", item);
            WorkReviewFixRows.lock(c, ReviewIds.reviewId(target.repository(), target.number()));
            if (competing(c, item, target) != null || WorkPlanRestart.publicationRefusal(c, history) != null)
                return new Outcome(409, "restart_effect_pending", item);
            try (PreparedStatement ps = c.prepareStatement("""
                    UPDATE work_restart_close SET claimed_at=now()
                     WHERE work_item_id=? AND generation=? AND revision=? AND binding=? AND target_digest=?
                       AND state='sending' AND claimed_at IS NULL
                    """)) {
                ps.setString(1, item.workItemId());
                ps.setLong(2, item.generation());
                ps.setLong(3, before.preview().revision());
                ps.setString(4, before.preview().binding());
                ps.setString(5, before.closure().digest());
                return ps.executeUpdate() == 1 ? new Outcome(200, "restart_close_claimed", item)
                        : new Outcome(409, "restart_close_pending", item);
            }
        });
        return result.status() == 200;
    }

    /** Neither a success response nor a timeout proves closure. */
    void send(WorkItemEvent item, WorkResumePreview.Checked before) {
        Target target = before.closure().target();
        try {
            if (target.head().equals(branches.head(item, target.branch())) && claim(item, before))
                client(item).close(target);
        } catch (RuntimeException ambiguous) {
            // Reconcile below even if the response was lost.
        }
        boolean closed;
        try {
            closed = client(item).inspect(target) == State.CLOSED;
        } catch (RuntimeException unknown) {
            closed = false;
        }
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                UPDATE work_restart_close SET state=?,updated_at=now()
                 WHERE work_item_id=? AND generation=? AND state='sending'
                """)) {
            ps.setString(1, closed ? "closed" : "uncertain");
            ps.setString(2, item.workItemId());
            ps.setLong(3, item.generation());
            ps.executeUpdate();
        } catch (SQLException failure) {
            throw WorkSourceRegistry.database(failure);
        }
    }

    static void applied(Connection c, WorkItemEvent item, WorkResumeDecision command) throws SQLException {
        if (!command.checked().closure().confirmed()) return;
        try (PreparedStatement ps = c.prepareStatement("""
                UPDATE work_restart_close SET state='applied',updated_at=now()
                 WHERE work_item_id=? AND generation=? AND choice=? AND target_digest=? AND state <> 'applied'
                """)) {
            ps.setString(1, item.workItemId());
            ps.setLong(2, item.generation());
            ps.setString(3, command.request().choice().name());
            ps.setString(4, command.checked().closure().digest());
            if (ps.executeUpdate() != 1) throw new IllegalStateException("Lost restart reservation");
        }
    }
}
