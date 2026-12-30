package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkReviewFixLifecycle;
import dev.codespire.encryption.EncryptionService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import javax.sql.DataSource;

/** V213. Keep only safe identities and cause codes, independently of log sizes and repair rounds. */
@ApplicationScoped
public class WorkCheckHandoffs {
    @Inject WorkItemStore store;
    @Inject DataSource dataSource;
    @Inject EncryptionService encryption;
    @Inject ObjectMapper mapper;

    public record Check(int number, String name, CheckCause cause) {}

    private static String bind(PreparedStatement ps, WorkItemEvent item) throws SQLException {
        WorkExecution execution = item.progress().execution();
        ps.setString(1, item.workItemId());
        ps.setLong(2, item.generation());
        ps.setObject(3, item.progress().attemptId());
        ps.setObject(4, item.repositoryId());
        ps.setLong(5, execution.pullRequest().number());
        ps.setString(6, execution.head());
        return "work-check-handoff:" + item.workItemId() + ":" + item.generation() + ":" + item.progress().attemptId()
                + ":" + item.repositoryId() + ":" + execution.pullRequest().number() + ":" + execution.head();
    }

    WorkItemTransitions.Outcome handOver(Connection c, List<EventEnvelope> history, WorkReviewCheckRepair repair,
                                         WorkReviewCheckRepair.Place place) throws SQLException, IOException {
        WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
        if (repair.base() == null && !repair.evidence().targets().isEmpty())
            record(c, item, repair.evidence().targets());
        WorkItemEvent next = WorkReviewFixLifecycle.handed(item, repair.reasonAt(place), item.progress().execution());
        store.appendDecision(c, history, next, "review-fix-evidence:" + item.progress().attemptId());
        return new WorkItemTransitions.Outcome(200, next.reason(), next);
    }

    void record(Connection c, WorkItemEvent item, List<WorkReviewFixPrompt.Target> targets) throws SQLException, IOException {
        List<Check> checks = targets.stream().map(t -> new Check(t.number(), t.checkName(), t.cause())).toList();
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO work_check_handoff(work_item_id,generation,attempt_id,repository_id,pr_number,head_commit,checks)
                VALUES (?,?,?,?,?,?,?)
                """)) {
            String aad = bind(ps, item);
            ps.setBytes(7, encryption.encrypt(mapper.writeValueAsBytes(checks), aad));
            ps.executeUpdate();
        }
    }

    /** Read only the exact hand-off. A later review of the same commit has its own attempt. */
    List<Check> find(WorkItemEvent item) {
        if (item.progress().execution() == null || item.progress().execution().pullRequest() == null) return List.of();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     SELECT checks FROM work_check_handoff WHERE work_item_id=? AND generation=? AND attempt_id=?
                         AND repository_id=? AND pr_number=? AND head_commit=?
                     """)) {
            String aad = bind(ps, item);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return List.of();
                return mapper.readValue(encryption.decrypt(rs.getBytes(1), aad), new TypeReference<List<Check>>() {});
            }
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        catch (IOException failure) { throw new IllegalStateException("Unreadable check hand-off", failure); }
    }
}
