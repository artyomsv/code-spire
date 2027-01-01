package dev.codespire.orchestrator.work;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;

/** The rows of the factory queue: every effect that waits for a slot, in no order ({@link FactoryOrder} makes one). */
@ApplicationScoped
public class FactoryQueueRows {

    /**
     * A build continues its item when the item has an older build of the same generation. That covers every entry mode:
     * a later step, a retry, a land fix and a review fix each start another build in the generation, and a readmission
     * starts a new generation with a first build. A specification whose read is deferred waits for its time, not for a slot.
     * The last two columns are where the build of the row can be read, and whether the worker must make images for it. A build whose start {@link WorkStarts} did not find yet has
     * none here, and its claim looks for itself. While no run worker reports its status, work that came back waits a minute
     * before it goes again: nobody knows the right host then, and each try of a build asks the tracker and the forge.
     */
    private static final String PENDING = """
            SELECT 'CHECK' AS kind, e.attempt_id, e.work_item_id, w.repository_id, e.created_at, r.held_host, e.needs_images
              FROM work_verify_effect e JOIN work_item w ON w.id = e.work_item_id LEFT JOIN factory_run r ON r.run_id = e.run_id
             WHERE e.state = 'pending' AND e.needs_slot AND (e.given_back_at IS NULL OR e.given_back_at <= now() - INTERVAL '1 minute'
                   OR EXISTS (SELECT 1 FROM run_worker))
            UNION ALL
            SELECT CASE WHEN EXISTS (SELECT 1 FROM work_run_effect older WHERE older.work_item_id = e.work_item_id
                                        AND older.generation = e.generation AND older.created_at < e.created_at)
                        THEN 'CONTINUATION' ELSE 'FIRST_BUILD' END, e.attempt_id, e.work_item_id, w.repository_id, e.created_at, r.held_host, false
              FROM work_run_effect e JOIN work_item w ON w.id = e.work_item_id LEFT JOIN factory_run r ON r.run_id = e.start_run_id
             WHERE e.state = 'pending' AND (e.given_back_at IS NULL OR e.given_back_at <= now() - INTERVAL '1 minute'
                   OR EXISTS (SELECT 1 FROM run_worker))
            UNION ALL
            SELECT 'DRAFT', e.attempt_id, e.work_item_id, w.repository_id, e.created_at, NULL, false
              FROM work_prepare_effect e JOIN work_item w ON w.id = e.work_item_id
             WHERE e.state = 'pending' AND (e.retry_after IS NULL OR e.retry_after <= now())
            """;

    // A proven miss can return to the queue only while its generation is still active.
    private static final String CURRENT = "w.generation=e.generation AND w.workflow_status='active'";
    private static final String RESOLVED = " SET state=CASE WHEN " + CURRENT + " THEN 'pending' ELSE 'refused' END,"
            + "reason=CASE WHEN " + CURRENT + " THEN 'dispatch_resolved_never_ran' ELSE 'work_item_invalidated' END,";
    private static final String NEVER_RAN = " FROM factory_run r, work_item w WHERE w.id=e.work_item_id AND e.run_id=r.run_id AND e.state='uncertain' AND e.result_payload IS NULL"
            + " AND r.status='failed' AND r.failure_cause='DISPATCH_FAILED'";

    private static final String REARM_BUILDS = "UPDATE work_run_effect e" + RESOLVED
            + "waits_for_host_since=NULL,given_back_at=NULL" + NEVER_RAN + " AND (e.dispatched_at IS NULL OR e.dispatched_at=r.started_at)";

    private static final String REARM_DRAFTS = "UPDATE work_prepare_effect e" + RESOLVED
            + "updated_at=now()" + NEVER_RAN;

    @Inject WorkDispatch sends;
    @Inject
    DataSource dataSource;

    /** The rows alone. A caller that also needs the counts takes both from {@link FactoryQueueView#find()}. */
    public List<FactoryOrder.Pending> pending() {
        try (Connection c = dataSource.getConnection()) {
            return pending(c);
        } catch (SQLException failure) {
            throw WorkSourceRegistry.database(failure);
        }
    }

    static List<FactoryOrder.Pending> pending(Connection c) throws SQLException {
        List<FactoryOrder.Pending> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(PENDING); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                rows.add(new FactoryOrder.Pending(FactoryOrder.Kind.valueOf(rs.getString(1)), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getObject(4, UUID.class), rs.getTimestamp(5).toInstant(),
                        new SlotNeeds(rs.getString(6), rs.getBoolean(7))));
            }
        }
        return rows;
    }

    /** The checks that need no slot: they have no commands, so the answer is known without a run worker. */
    List<UUID> checksWithoutCommands() {
        List<UUID> attempts = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT attempt_id FROM work_verify_effect"
                     + " WHERE state = 'pending' AND NOT needs_slot ORDER BY created_at");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                attempts.add(rs.getObject(1, UUID.class));
            }
        } catch (SQLException failure) {
            throw WorkSourceRegistry.database(failure);
        }
        return attempts;
    }

    /**
     * Puts a claimed row back in the queue when its run is proven never to have started: an administrator's dispatch
     * resolution records that as DISPATCH_FAILED. Nothing else may re-arm an uncertain claim. It waits for a host from now on: a
     * wait before that dispatch ended with it, and would now be over at once.
     *
     * <p>Of a build only the send that the run failed with: another claim can hold the row while this waits for it. No send in
     * the row means that an older orchestrator made it, and then the run alone decides, as before.
     */
    void rearmNeverRan() {
        for (var kind : List.of(WorkDispatch.Kind.BUILD, WorkDispatch.Kind.DRAFT, WorkDispatch.Kind.VERIFY))
            sends.recoverUnsent(kind);
        for (String rearm : List.of(REARM_BUILDS, REARM_DRAFTS)) {
            try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(rearm)) {
                ps.executeUpdate();
            } catch (SQLException failure) {
                throw WorkSourceRegistry.database(failure);
            }
        }
    }
}
