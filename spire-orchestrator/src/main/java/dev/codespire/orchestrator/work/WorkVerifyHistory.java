package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.RunVerification;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkVerification;
import dev.codespire.encryption.EncryptionService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

/**
 * What the last verify of an item found, for the build that retries it (M4, spec §4.4). Read from the verify
 * outbox, not from progress: starting a build clears the execution, and the next claim overwrites the run.
 */
@ApplicationScoped
public class WorkVerifyHistory {
    /** The retry prompt's share: enough output to act on, never a log's worth of prompt. */
    static final int MAX_PROMPT_SECTION_CHARS = 8000;
    private static final String SHORTENED = "\n[output shortened]";

    @Inject EncryptionService encryption;
    @Inject ObjectMapper mapper;

    /** @param head the checkpoint the failed verify checked, which a retry starts from */
    public record Previous(String runId, String head, WorkVerification verification) {}

    /** Under the item lock, confirm the original dispatch, the parked checkpoint and the worker's result. */
    boolean stillHeld(Connection c, WorkItemEvent item) throws SQLException, IOException {
        WorkExecution execution = item.progress().execution();
        if (execution == null || execution.acceptance() != null || execution.verification() == null
                || !execution.verificationAttempt().equals(item.progress().attemptId())
                || !"verify".equals(item.progress().attemptPhase()) || !"completed".equals(item.progress().attemptState())
                || !execution.build().workItemId().equals(item.workItemId()) || execution.build().generation() != item.generation()
                || !execution.build().preparationBinding().equals(item.preparation().binding())
                || item.steps() != null && item.steps().lost().contains(execution.runId())) return false;
        WorkVerification result = execution.verification();
        // Whether the latest policy would skip this result is not asked: the held build is valid either way.
        if ("verify_failed".equals(item.reason()) ? result.outcome() != WorkVerification.Outcome.FAILED
                : !result.acceptable()) return false;
        return parkedResultMatches(c, item);
    }

    /** The run still waits at its checkpoint, unheld, and the worker's stored result is the one the item carries. */
    private boolean parkedResultMatches(Connection c, WorkItemEvent item) throws SQLException, IOException {
        WorkExecution execution = item.progress().execution();
        WorkVerification result = execution.verification();
        // The gate can be answered between committing the result decision and marking its inbox row applied.
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT v.result FROM factory_run r
                JOIN work_run_effect b ON b.run_id=r.run_id AND b.work_item_id=r.work_item_id AND b.attempt_id=r.work_phase_attempt_id
                JOIN work_verify_effect v ON v.run_id=r.run_id AND v.work_item_id=r.work_item_id AND v.generation=b.generation
                WHERE r.run_id=? AND r.work_item_id=? AND r.kind='BUILD' AND r.status='awaiting_delivery'
                  AND r.checkpoint_head=? AND r.step_index IS NOT DISTINCT FROM ?
                  AND b.generation=? AND b.attempt_id=? AND b.preparation_binding=? AND b.result_payload IS NULL
                  AND v.attempt_id=? AND v.head=r.checkpoint_head AND v.outcome=?
                  AND (v.state='reported' OR (v.state='applied' AND v.reason IS NULL))
                  AND NOT EXISTS (SELECT 1 FROM work_run_hold_outbox h WHERE h.run_id=r.run_id)
                FOR SHARE OF r
                """)) {
            ps.setString(1, execution.runId());
            ps.setString(2, item.workItemId());
            ps.setString(3, execution.head());
            ps.setObject(4, WorkStepAssembly.buildsStep(item) ? item.steps().index() : null, java.sql.Types.INTEGER);
            ps.setLong(5, item.generation());
            ps.setObject(6, execution.build().buildAttemptId());
            ps.setString(7, execution.build().preparationBinding());
            ps.setObject(8, result.attemptId());
            ps.setString(9, result.outcome().name());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return false;
                var stored = mapper.readValue(encryption.decrypt(rs.getBytes(1), WorkVerifyResults.aad(result.attemptId())),
                        RunVerification.RunWorkVerified.class);
                return stored.equals(new RunVerification.RunWorkVerified(execution.runId(), execution.build(), result));
            }
        }
    }

    /**
     * Whether the worker reported this verify result and the inbox has not applied it yet. A retry reads its start and
     * diagnostics from applied results only, so until then a Retry build would start from the base. A result made
     * without a verify (a failed or lost step run) has no row and never waits.
     */
    boolean resultPending(Connection c, WorkVerification result) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM work_verify_effect WHERE attempt_id=? AND state='reported'")) {
            ps.setObject(1, result.attemptId());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** The latest applied verify of this generation that did not pass, if any. Caller holds the item lock. */
    public Optional<Previous> lastNotPassed(Connection c, String workItemId, long generation) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT attempt_id,run_id,head,result FROM work_verify_effect
                WHERE work_item_id=? AND generation=? AND state='applied' AND outcome<>'PASSED' AND reason IS NULL
                ORDER BY created_at DESC LIMIT 1
                """)) {
            ps.setString(1, workItemId);
            ps.setLong(2, generation);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                UUID attempt = rs.getObject(1, UUID.class);
                RunVerification.RunWorkVerified result = mapper.readValue(
                        encryption.decrypt(rs.getBytes(4), WorkVerifyResults.aad(attempt)), RunVerification.RunWorkVerified.class);
                return Optional.of(new Previous(rs.getString(2), rs.getString(3), result.verification()));
            } catch (IOException unreadable) {
                throw new IllegalStateException("The last verify of " + workItemId + " could not be read", unreadable);
            }
        }
    }

    /**
     * The latest applied verify of this generation that did not pass, among the runs of the item's current plan step (M4
     * slice 3, decision 11): an earlier step's failure is not this step's, and its failed checkpoint is not this step's
     * start. The item, its generation and its cursor name the step, so no caller can cross a generation with an index.
     */
    public Optional<Previous> lastNotPassedAtCurrentStep(Connection c, WorkItemEvent item) throws SQLException {
        String workItemId = item.workItemId();
        int step = item.steps().index();
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT v.attempt_id,v.run_id,v.head,v.result FROM work_verify_effect v JOIN factory_run r ON r.run_id=v.run_id
                WHERE v.work_item_id=? AND v.generation=? AND r.step_index=? AND v.state='applied' AND v.outcome<>'PASSED' AND v.reason IS NULL
                ORDER BY v.created_at DESC LIMIT 1
                """)) {
            ps.setString(1, workItemId);
            ps.setLong(2, item.generation());
            ps.setInt(3, step);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                UUID attempt = rs.getObject(1, UUID.class);
                RunVerification.RunWorkVerified result = mapper.readValue(
                        encryption.decrypt(rs.getBytes(4), WorkVerifyResults.aad(attempt)), RunVerification.RunWorkVerified.class);
                return Optional.of(new Previous(rs.getString(2), rs.getString(3), result.verification()));
            } catch (IOException unreadable) {
                throw new IllegalStateException("The last verify of step " + step + " of " + workItemId + " could not be read", unreadable);
            }
        }
    }

    /**
     * Whether a run of the item's current plan step reached ready, which started its verify. The run worker released the
     * step's start the moment the first run built from it was ready, so after that the start is gone for good (decision 11).
     */
    public boolean readyAtCurrentStep(Connection c, WorkItemEvent item) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT 1 FROM work_verify_effect v JOIN factory_run r ON r.run_id=v.run_id
                WHERE v.work_item_id=? AND v.generation=? AND r.step_index=?
                """)) {
            ps.setString(1, item.workItemId());
            ps.setLong(2, item.generation());
            ps.setInt(3, item.steps().index());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Whether a retry can continue from the previous checkpoint, or must start again from the base. */
    public static boolean checkpointReadable(WorkVerification verification) {
        return !"checkpoint_missing".equals(verification.reason());
    }

    /**
     * Whether the next build may start from this one. Not when its commits could not be read, and not when a build waited too
     * long for its host ({@link WorkHostWait}).
     */
    public boolean canStartFrom(Connection c, Previous previous) {
        try {
            return checkpointReadable(previous.verification()) && !WorkRunHoldOutbox.isHeld(c, previous.runId());
        } catch (SQLException failure) {
            throw WorkSourceRegistry.database(failure);
        }
    }

    /** The section a retried build's prompt gains: what failed, and where this one starts, as {@link #canStartFrom} says now. */
    public String promptSection(Connection c, Previous previous) {
        return canStartFrom(c, previous) ? continuingPromptSection(previous.verification()) : freshPromptSection(previous.verification());
    }

    /** For a retry that starts from the build that failed. */
    static String continuingPromptSection(WorkVerification verification) {
        return promptSection(verification, "This build starts from that build's last commit. Fix what the checks found.\n");
    }

    /** For a retry that cannot start from it. */
    static String freshPromptSection(WorkVerification verification) {
        return promptSection(verification, "Its commits could not be read, so this build starts again from the base.\n");
    }

    /** A retry inside a land fix, which never resumes a checkpoint: it starts from the approved head again (M4 land, A7). */
    public static String landFixPromptSection(WorkVerification verification) {
        return promptSection(verification, "This build starts again from the pull request's approved head, not from that build. "
                + "Fix what the checks found as well.\n");
    }

    private static String promptSection(WorkVerification verification, String start) {
        StringBuilder section = new StringBuilder("\n\nThe previous build of this task did not pass verification.\n");
        section.append(start);
        for (WorkVerification.CheckResult check : verification.checks()) {
            section.append("\nCommand: ").append(check.command())
                    .append("\nExit code: ").append(check.exitCode() == null ? "did not run" : check.exitCode());
            if (check.exitCode() != null && check.exitCode() != 0 && !check.outputTail().isEmpty())
                section.append("\nLast output:\n").append(check.outputTail());
        }
        if (verification.checks().isEmpty()) section.append("\nReason: ").append(verification.reason());
        if (section.length() <= MAX_PROMPT_SECTION_CHARS) return section.toString();
        return section.substring(0, MAX_PROMPT_SECTION_CHARS - SHORTENED.length()) + SHORTENED;
    }
}
