package dev.codespire.runworker;

import dev.codespire.contract.event.RunWorkHeldElsewhere;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunRuntime;
import dev.codespire.secrets.WithoutText;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * Tells the orchestrator where the finished builds can be read, because what it knows can be old (artyomsv/code-spire#680).
 *
 * <p><b>The rule:</b> while the disk of a build is here, its host says who can read the build: every host of the arm when a store
 * has it too, else this host. After another host gave a permit back because it could not read the object, it is this host only,
 * for as long as that is on record: the other one leaves the later permits to this host, so none may go out while this host is
 * away ({@link HeldElsewhere#isLeftToItsHost}). When the disk was dropped, each worker of the arm says that every host can. Of any other build a
 * worker says nothing, so two hosts never write over each other. Under another name than the row has, a worker says only its own
 * host: another host that finds the object broken would give the work back to the old name.
 *
 * <p>Two states need this. The host got a new name, or its old one back, and the orchestrator looks for a host that no worker
 * names. Or work was given back while the store was silent, so only the host of the disk was named, and then the disk was
 * dropped: any worker of the arm repairs that, also when that host is gone.
 *
 * <p>Each place is said once after a start, and once more when the disk is gone, until the broker has it. A build whose row has another name than this host is named at
 * each sweep: another host that reads the row can say the old name again. It asks for nothing to be sent again: the build ended,
 * and its answer reached the broker before this can.
 */
@ApplicationScoped
public class HeldPlaces {

    private static final Logger LOG = Logger.getLogger(HeldPlaces.class);

    private static final String FINISHED = """
            SELECT run_id, stored_at IS NOT NULL, handoff_dropped_at IS NOT NULL, held_on=?,
                EXISTS (SELECT 1 FROM runworker.work_publication_declined d WHERE d.run_id=work_run.run_id AND d.cause=?)
            FROM runworker.work_run
            WHERE held_by=? AND state='ready' AND ready_sent_at IS NOT NULL
                AND released_at IS NULL AND NOT release_pending ORDER BY run_id
            """;

    @Inject
    DataSource dataSource;

    @Inject
    WorkRunStore store;

    @Inject
    RunHost host;

    @Inject
    RunRuntime runtime;

    @Inject
    RunResultReporter results;

    /** What the broker took for each run, since this worker started. */
    private final Map<String, Told> told = new ConcurrentHashMap<>();

    /** @param isDropped whether the disk was gone then: before that, another host may have named fewer hosts after this one */
    private record Told(String place, boolean isDropped) {
    }

    /**
     * @param isOfThisHost whether its row names this host
     * @param isLeftToItsHost whether another host gave a permit back because only the host of the disk can publish it
     * @param order the number of this look ({@link PlaceOrder})
     */
    private record Held(String runId, boolean isStored, boolean isDropped, boolean isOfThisHost, boolean isLeftToItsHost,
                        long order) {
    }

    @Scheduled(every = "${spire.run.held-retention-sweep}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP,
            skipExecutionIf = Scheduled.ApplicationNotRunning.class)
    void sweep() {
        try {
            List<Held> builds = finished();
            told.keySet().retainAll(builds.stream().map(Held::runId).toList());
            // The dropped ones first: they need no answer of the runtime.
            if (tellOfTheStored(builds)) {
                tellOfThisDisk(builds);
            }
        } catch (SQLException | RuntimeException failure) {
            LOG.warn("where the finished builds are could not be told; the next sweep tries again", WithoutText.of(failure));
        }
    }

    /** @return false when the broker takes nothing now: each more try would wait for it as long */
    private boolean tellOfTheStored(List<Held> builds) {
        for (Held build : builds) {
            if (isReadByEachHost(build) && !isTold(build, host.placeOf(true)) && !tell(build, host.placeOf(true))) {
                return false;
            }
        }
        return true;
    }

    private void tellOfThisDisk(List<Held> builds) {
        List<Held> open = builds.stream().filter(build -> !isReadByEachHost(build))
                .filter(build -> !build.isOfThisHost() || !isTold(build, placeOnThisDisk(build))).toList();
        if (open.isEmpty()) {
            return; // The runtime is not asked for its units when there is nothing to say.
        }
        Map<String, RunHandle> units = runtime.discoverUnits().stream()
                .collect(Collectors.toMap(RunHandle::runId, Function.identity(), (first, second) -> first));
        for (Held build : open) {
            RunHandle unit = units.get(build.runId());
            if (unit != null && HeldHosts.isMadeHere(runtime, unit, build.isStored()) && !tell(build, placeOnThisDisk(build))) {
                return;
            }
        }
    }

    private String placeOnThisDisk(Held build) {
        return build.isOfThisHost() && !build.isLeftToItsHost() ? host.placeOf(build.isStored()) : host.id();
    }

    /** The object is the only copy, and this arm reads it from any host. On another arm its unit stays, and says where. */
    private boolean isReadByEachHost(Held build) {
        return build.isStored() && build.isDropped() && host.armOfDropped() != null;
    }

    private boolean isTold(Held build, String place) {
        return new Told(place, build.isDropped()).equals(told.get(build.runId()));
    }

    /** @return false when the broker did not take it */
    private boolean tell(Held build, String place) {
        UUID attempt;
        try {
            attempt = store.find(build.runId()).orElseThrow().execution().work().buildAttemptId();
        } catch (RuntimeException unreadable) {
            // One row that cannot be read must not hide the others.
            LOG.warnf(WithoutText.of(unreadable), "where the build of run %s is could not be told", build.runId());
            return true;
        }
        if (!results.report(new RunWorkHeldElsewhere(build.runId(), attempt, build.runId(), place, null).inOrder(build.order()))) {
            return false;
        }
        told.put(build.runId(), new Told(place, build.isDropped()));
        return true;
    }

    /**
     * Only builds whose end the broker has: before that the orchestrator may still wait for the build itself.
     */
    private List<Held> finished() throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            long order = PlaceOrder.next(c);
            try (PreparedStatement ps = c.prepareStatement(FINISHED)) {
                ps.setString(1, host.id());
                ps.setString(2, RunWorkStoreUnavailable.HELD_ELSEWHERE);
                ps.setString(3, host.arm());
                List<Held> rows = new ArrayList<>();
                try (ResultSet found = ps.executeQuery()) {
                    while (found.next()) {
                        rows.add(new Held(found.getString(1), found.getBoolean(2), found.getBoolean(3), found.getBoolean(4),
                                found.getBoolean(5), order));
                    }
                }
                return rows;
            }
        }
    }
}
