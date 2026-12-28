package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.PullRequestLander;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * Reads the pull request of a completed item once, for the Deliver step of its page. {@link WorkPullRequestWatch} stops at
 * the merge, so its last answer can still say open, and an item that landed by a webhook may have none. It changes no item.
 *
 * <p>{@code is_final} of the kept row ends the reads for good. A read that gave no such answer waits {@link #RETRY}; that
 * wait is in memory only, so a restart asks once more.
 */
@ApplicationScoped
public class WorkFinishedPullRequests {
    private static final Logger LOG = Logger.getLogger(WorkFinishedPullRequests.class);
    /** Few, because every item that was completed before this version is read once after the upgrade. */
    static final int BATCH = 5;
    static final Duration RETRY = Duration.ofHours(6);
    /** The newest first: those are the pages that people open. The newest pull request of an item decides for it. */
    private static final String UNREAD = """
            SELECT w.id FROM work_item w WHERE w.workflow_status = 'completed' AND NOT w.id = ANY(?)
                AND (SELECT s.is_final FROM work_pull_request_state s WHERE s.work_item_id = w.id ORDER BY s.pr_number DESC LIMIT 1) IS NOT TRUE
            ORDER BY w.updated_at DESC, w.id LIMIT ?
            """;

    @Inject
    DataSource dataSource;
    @Inject
    WorkItemStore store;
    @Inject
    WorkLandReads reads;
    @Inject
    WorkPullRequestStates states;
    private final Map<String, Instant> waiting = new ConcurrentHashMap<>();

    @Scheduled(every = "${spire.work-pr-state-interval:2m}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    public void readNext() {
        Instant now = Instant.now();
        waiting.values().removeIf(until -> until.isBefore(now));
        for (String id : unread(waiting.keySet())) {
            waiting.put(id, now.plus(RETRY));
            try {
                read(id);
            } catch (RuntimeException failure) {
                LOG.warnf(failure, "Work item %s: the pull request of the completed item was not read for its page", id);
            }
        }
    }

    private void read(String id) {
        WorkItemEvent item = store.load(id);
        WorkExecution execution = item == null ? null : item.progress().execution();
        if (execution == null || execution.pullRequest() == null) return;
        long number = execution.pullRequest().number();
        Instant began = states.now();
        PullRequestLander.LandState pullRequest = reads.readPullRequest(item, number);
        if (pullRequest != null) states.record(id, new WorkPullRequestStates.Read(number, pullRequest, began));
    }

    List<String> unread(Set<String> except) {
        List<String> ids = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(UNREAD)) {
            ps.setArray(1, c.createArrayOf("text", except.toArray()));
            ps.setInt(2, BATCH);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) ids.add(rs.getString(1));
            }
        } catch (SQLException failure) {
            throw WorkSourceRegistry.database(failure);
        }
        return ids;
    }
}
