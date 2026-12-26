package dev.codespire.runworker;

import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunRuntime;
import dev.codespire.secrets.WithoutText;
import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * Which host a held build is on (artyomsv/code-spire#680). Only the host that has something may say that it is gone: every
 * other one finds nothing, whether it is there or not.
 */
@ApplicationScoped
public class HeldHosts {

    /**
     * The build is on the asking worker's host. A row without a host is on none: nobody knows whose it is. One parameter:
     * {@link RunHost#id}.
     */
    static final String IS_HERE = "held_on=?";

    /**
     * The asking worker may record that nothing of the build is left. Beside its own builds these are the ones whose disk was
     * dropped: nothing of them is on their host, which may be gone too. Two parameters: that of {@link #IS_HERE} and
     * {@link RunHost#armOfDropped}.
     */
    static final String MAY_BE_RECORDED_GONE = "(" + IS_HERE + " OR (handoff_dropped_at IS NOT NULL AND held_by=?))";

    /** {@link RunHost} has its name by then, and no channel has started. */
    private static final int AFTER_THE_HOST = WorkerDrain.BEFORE_THE_CHANNELS + 1;

    private static final Logger LOG = Logger.getLogger(HeldHosts.class);

    private final RuntimeQuestion question = new RuntimeQuestion();

    /** For one question to the runtime. The next sweep asks again. */
    Duration listLimit = Duration.ofSeconds(30);

    @Inject
    DataSource dataSource;

    @Inject
    RunHost host;

    @Inject
    RunRuntime runtime;

    /** A row of an older worker, and whether a build store has its build. */
    private record Unnamed(String runId, boolean isStored) {
    }

    void start(@Observes @Priority(AFTER_THE_HOST) StartupEvent event) {
        KnownHosts.add(dataSource, host);
        nameOldRows();
        KnownHosts.warnAboutRowsWithoutAHost(dataSource, host);
        warnAboutAnotherName();
    }

    /**
     * Names the rows that an older worker wrote. A failure changes nothing: until the next sweep nobody removes them.
     *
     * @return how many rows it named
     */
    int nameOldRows() {
        try {
            int named = (host.takesBuilds() ? nameAll() : 0) + nameListed();
            if (named > 0) {
                LOG.infof("%d row(s) of an older run worker now name this host, %s", named, host.id());
            }
            return named;
        } catch (SQLException | RuntimeException failure) {
            LOG.warn("the builds of an older run worker could not be given a host; the next sweep tries again",
                    WithoutText.of(failure));
            return 0;
        }
    }

    /** Every row without a host, while no other host of this arm is known: then this one made them all. */
    private int nameAll() throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                UPDATE runworker.work_run SET held_on=? WHERE held_on IS NULL AND held_by=?
                    AND
                """ + KnownHosts.NO_OTHER_ONE)) {
            ps.setString(1, host.id());
            ps.setString(2, host.arm());
            ps.setString(3, host.arm());
            ps.setString(4, host.id());
            ps.setString(5, host.arm());
            ps.setString(6, host.id());
            return ps.executeUpdate();
        }
    }

    /** Rows whose unit is here, whatever the other rows say. No connection is held while the runtime is asked. */
    private int nameListed() throws SQLException {
        List<Unnamed> unnamed = unnamed();
        if (unnamed.isEmpty()) {
            return 0;
        }
        int named = 0;
        for (Unnamed row : question.ask(() -> listedHere(unnamed), listLimit)) {
            named += name(row);
        }
        return named;
    }

    private List<Unnamed> listedHere(List<Unnamed> unnamed) {
        Map<String, RunHandle> units = runtime.discoverUnits().stream()
                .collect(Collectors.toMap(RunHandle::runId, Function.identity(), (first, second) -> first));
        return unnamed.stream().filter(row -> units.containsKey(row.runId())
                && isMadeHere(runtime, units.get(row.runId()), row.isStored())).toList();
    }

    /**
     * A listed unit is the build, but for a build in a store on an arm that can publish it from any host: there it may be a
     * publisher only. Then the disk of the build says where it was made.
     */
    static boolean isMadeHere(RunRuntime runtime, RunHandle unit, boolean isStored) {
        return !isStored || !(runtime instanceof PublicationRuntime publication) || publication.unitOutlivesItsWork()
                || publication.checkpointReadable(unit);
    }

    private List<Unnamed> unnamed() throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT run_id,stored_at IS NOT NULL FROM runworker.work_run
                WHERE held_on IS NULL AND held_by=? AND released_at IS NULL
                """)) {
            ps.setString(1, host.arm());
            List<Unnamed> rows = new ArrayList<>();
            try (ResultSet found = ps.executeQuery()) {
                while (found.next()) {
                    rows.add(new Unnamed(found.getString(1), found.getBoolean(2)));
                }
            }
            return rows;
        }
    }

    /** Not when a store got the build since the row was read: what the runtime listed may be a publisher only. */
    private int name(Unnamed row) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "UPDATE runworker.work_run SET held_on=? WHERE run_id=? AND held_on IS NULL AND (stored_at IS NOT NULL)=?")) {
            ps.setString(1, host.id());
            ps.setString(2, row.runId());
            ps.setBoolean(3, row.isStored());
            return ps.executeUpdate();
        }
    }

    /**
     * A host that got a new name finds none of its builds. Nobody can tell it from a new host, so the log says what to do in
     * both cases. A worker that takes no builds has none of its own, and says nothing.
     */
    void warnAboutAnotherName() {
        if (!host.takesBuilds()) {
            return;
        }
        try {
            List<String> others = hostsOfOpenBuilds();
            if (!others.isEmpty() && !others.contains(host.id())) {
                LOG.warnf("This host is %s, and every open build of its arm is on another host. When it is a new host, do"
                        + " nothing. When it had another name before, nothing cleans up its builds until you change that name"
                        + " in the database. Run only a statement with a name that THIS host had before. Never run one with the"
                        + " name of another host: its builds would be recorded as removed while they are still there. %s", host.id(),
                        others.stream().map(this::renaming).collect(Collectors.joining(" ")));
            }
        } catch (SQLException | RuntimeException failure) {
            LOG.warn("the hosts of the open builds could not be read", WithoutText.of(failure));
        }
    }

    private String renaming(String old) {
        return "UPDATE runworker.work_run SET held_on='" + host.id() + "' WHERE held_on='" + old + "';";
    }

    /** A build that ended before it had a unit is never released, and left nothing on any host. */
    private List<String> hostsOfOpenBuilds() throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT DISTINCT COALESCE(held_on,?) FROM runworker.work_run
                WHERE held_by=? AND released_at IS NULL AND NOT (state='finished' AND unit_spec IS NULL) ORDER BY 1
                """)) {
            ps.setString(1, host.id());
            ps.setString(2, host.arm());
            List<String> hosts = new ArrayList<>();
            try (ResultSet found = ps.executeQuery()) {
                while (found.next()) {
                    hosts.add(found.getString(1));
                }
            }
            return hosts;
        }
    }
}
