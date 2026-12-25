package dev.codespire.runworker;

import dev.codespire.contract.event.RunWorkHeldElsewhere;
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
import java.util.function.Function;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * The host got a new name, and the builds on its disk still have the old one (artyomsv/code-spire#680). The orchestrator sends
 * their work to a host that no worker names any more, and gives no permit for them. So this worker says where they are, with
 * the message that it has for a build of another host. It asks for nothing to be sent again: the build ended, and its answer
 * reached the broker before this can.
 *
 * <p>The rows of this worker keep the old name until a person runs the statements of {@link HeldHosts}. So it says it at each
 * sweep: another host can name the old place again meanwhile. On a host that keeps its name there is nothing to say.
 */
@ApplicationScoped
public class HeldUnderAnotherName {

    private static final Logger LOG = Logger.getLogger(HeldUnderAnotherName.class);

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

    private record Named(String runId, boolean isStored) {
    }

    @Scheduled(every = "${spire.run.held-retention-sweep}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP,
            skipExecutionIf = Scheduled.ApplicationNotRunning.class)
    void sweep() {
        try {
            int told = tell();
            if (told > 0) {
                LOG.infof("%d waiting build(s) on this host have another host's name; the orchestrator now sends their work to %s",
                        told, host.id());
            }
        } catch (SQLException | RuntimeException failure) {
            LOG.warn("the builds that another name has could not be looked for; the next sweep tries again", WithoutText.of(failure));
        }
    }

    /** @return how many builds it told */
    private int tell() throws SQLException {
        List<Named> named = namedOtherwise();
        if (named.isEmpty()) {
            return 0; // The runtime is not asked for its units on a host that kept its name.
        }
        Map<String, RunHandle> units = runtime.discoverUnits().stream()
                .collect(Collectors.toMap(RunHandle::runId, Function.identity(), (first, second) -> first));
        int told = 0;
        for (Named build : named) {
            RunHandle unit = units.get(build.runId());
            if (unit != null && HeldHosts.isMadeHere(runtime, unit, build.isStored()) && isTold(build)) {
                told++;
            }
        }
        return told;
    }

    /** A build that a store has too stays readable by each host of the arm. */
    private boolean isTold(Named build) {
        UUID attempt = store.find(build.runId()).orElseThrow().execution().work().buildAttemptId();
        return results.report(new RunWorkHeldElsewhere(build.runId(), attempt, build.runId(), host.placeOf(build.isStored()), null));
    }

    /**
     * Only a build whose end the broker has: before that the orchestrator may still wait for the build itself, and would send it
     * again. One whose disk was dropped has no host any more.
     */
    private List<Named> namedOtherwise() throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT run_id, stored_at IS NOT NULL FROM runworker.work_run
                WHERE held_by=? AND held_on<>? AND state='ready' AND ready_sent_at IS NOT NULL
                    AND released_at IS NULL AND handoff_dropped_at IS NULL ORDER BY run_id
                """)) {
            ps.setString(1, host.arm());
            ps.setString(2, host.id());
            List<Named> rows = new ArrayList<>();
            try (ResultSet found = ps.executeQuery()) {
                while (found.next()) {
                    rows.add(new Named(found.getString(1), found.getBoolean(2)));
                }
            }
            return rows;
        }
    }
}
