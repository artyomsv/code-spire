package dev.codespire.orchestrator.work;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A work item of whose history no view can be made, as its row alone tells it. A search shows it like this, because its words can
 * bring the item onto a page that the plain list would show without it (artyomsv/code-spire#644): the other items stay
 * visible, and the total and the pages count it as one of them.
 */
record UnreadableWorkItem(String id, UUID sourceId, UUID repositoryId, String issueKey, String trackerUrl, long generation,
                          String phase, String workflowStatus, long revision, Instant updatedAt) {
    /** The reason the list gives; the dashboard has its words. */
    static final String REASON = "history_unreadable";

    static UnreadableWorkItem read(Connection c, String id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT source_id, repository_id, issue_key, tracker_url, generation, phase,"
                + " workflow_status, revision, updated_at FROM work_item WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet row = ps.executeQuery()) {
                row.next();
                return new UnreadableWorkItem(id, row.getObject("source_id", UUID.class), row.getObject("repository_id", UUID.class),
                        row.getString("issue_key"), row.getString("tracker_url"), row.getLong("generation"), row.getString("phase"),
                        row.getString("workflow_status"), row.getLong("revision"), row.getTimestamp("updated_at").toInstant());
            }
        }
    }

    /**
     * The view, when it has what the row of every item has. An event can be stored without a field that the view only copies.
     *
     * @throws IllegalStateException when it has not
     */
    static WorkItemResource.View whole(WorkItemResource.View view) {
        if (view.repositoryId() == null || view.issueKey() == null || view.generation() < 1 || view.phase() == null
                || view.workflowStatus() == null || view.reason() == null)
            throw new IllegalStateException("A field that every work item has is missing");
        return view;
    }

    /** What only the history knows is empty: the policy, the gate, the progress and the milestones. */
    WorkItemResource.View view(WorkItemSnapshot.Facts facts, String repository) {
        return new WorkItemResource.View(id, sourceId, repositoryId, repository, issueKey, trackerUrl, generation, phase, workflowStatus,
                REASON, null, revision, updatedAt, List.of(), List.of(), Map.of(), Map.of(), null, null, List.of(), null, null,
                null, null, null, facts.builds(), null, List.of(), null, null, List.of(), false, false, null, null, facts.costs(),
<<<<<<< HEAD
                facts.preparing(), null, facts.title(), null, null, null, null, null, null, null, null);
=======
                facts.preparing(), null, facts.title(), null, null, null, null, null, null, null, false);
>>>>>>> spire-base-0a89192b459d65772d08c686a41aeb05c8ce1e3c
    }
}
