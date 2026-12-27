package dev.codespire.orchestrator.factory;

import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.interceptor.Interceptor;
import org.jboss.logging.Logger;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;

/**
 * Keeps {@code /fix} on for a deployment that ran it before it became a repository setting (artyomsv/code-spire#625):
 * where {@code SPIRE_FACTORY_FIX_HARNESS} and {@code SPIRE_FACTORY_FIX_MODEL} are both set, every repository that exists
 * at the first start gets the switch on. The two values themselves are not taken over: a fix runs on the repository's
 * build setup, and a repository without one refuses and says so.
 *
 * <p>Only the first start does it, whatever the variables say then, so a switch that a person turned off stays off. Every
 * start reads the variables and logs a warning while either one is set.
 *
 * <p>For one release only. Remove it with {@link FactoryConfig#fix()} and the two variables in the release after.
 */
@ApplicationScoped
public class FixSwitchUpgrade {

    private static final Logger LOG = Logger.getLogger(FixSwitchUpgrade.class);

    /** Before the scheduler and the messaging channels, so no {@code /fix} is answered with the old state of a switch. */
    static final int PRIORITY = Interceptor.Priority.PLATFORM_BEFORE - 10;

    /** Any constant shared by every orchestrator; it names this one piece of startup work. */
    static final long UPGRADE_LOCK = 0x4649_5853_5749_54L;

    /** The {@code app_setting} that says the first start is over. */
    static final String SEEDED = "factory-fix.switches-seeded";

    /** Who a seeded row names, so the screen shows that no person turned it on. */
    static final String SEEDED_BY = "upgrade";

    @Inject
    DataSource dataSource;

    @Inject
    FactoryConfig config;

    /**
     * @param switchedOn   how many repositories the first start switched on
     * @param withoutSetup how many of them have no build setup, so {@code /fix} is refused there
     */
    record Seeded(int switchedOn, int withoutSetup) {
        static final Seeded NOTHING = new Seeded(0, 0);
    }

    void onStart(@Observes @Priority(PRIORITY) StartupEvent started) {
        warn(seedOnce());
    }

    /** One transaction under one lock: a second orchestrator starts reading after the first has committed the mark. */
    Seeded seedOnce() {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                Seeded seeded = seedOnce(c);
                c.commit();
                return seeded;
            } catch (SQLException | RuntimeException failure) {
                c.rollback();
                throw failure;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("The /fix switches of the repositories could not be set for the upgrade", e);
        }
    }

    private Seeded seedOnce(Connection c) throws SQLException {
        try (PreparedStatement lock = c.prepareStatement("SELECT pg_advisory_xact_lock(?)")) {
            lock.setLong(1, UPGRADE_LOCK);
            lock.execute();
        }
        if (!markFirstStart(c) || !wasEnabled()) {
            return Seeded.NOTHING;
        }
        int switchedOn;
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO repository_fix_settings(repository_id, enabled, updated_by)"
                + " SELECT id, TRUE, ? FROM repository ON CONFLICT (repository_id) DO NOTHING")) {
            ps.setString(1, SEEDED_BY);
            switchedOn = ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT count(*) FROM repository_fix_settings f WHERE f.updated_by = ? AND NOT EXISTS
                    (SELECT 1 FROM repository_build_defaults d WHERE d.repository_id = f.repository_id)
                """)) {
            ps.setString(1, SEEDED_BY);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return new Seeded(switchedOn, rs.getInt(1));
            }
        }
    }

    /** Written also where the variables are not set: setting them later must not turn a switch on. */
    private static boolean markFirstStart(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO app_setting (key, value) VALUES (?, 'true') ON CONFLICT (key) DO NOTHING")) {
            ps.setString(1, SEEDED);
            return ps.executeUpdate() == 1;
        }
    }

    /** Both, as before: with one of them missing every {@code /fix} was refused. */
    private boolean wasEnabled() {
        return oldHarness().isPresent() && oldModel().isPresent();
    }

    private Optional<String> oldHarness() {
        return config.fix().harness().filter(text -> !text.isBlank());
    }

    private Optional<String> oldModel() {
        return config.fix().model().filter(text -> !text.isBlank());
    }

    /** On every start while either variable is set: a variable that does nothing must not stay unnoticed. */
    private void warn(Seeded seeded) {
        if (oldHarness().isEmpty() && oldModel().isEmpty()) {
            return;
        }
        LOG.warn("SPIRE_FACTORY_FIX_HARNESS and SPIRE_FACTORY_FIX_MODEL no longer configure /fix. It is a switch of each"
                + " repository now, in Settings → Repositories, on the Factory tab, and it runs on the repository's build"
                + " setup. Remove both variables: the next release does not read them.");
        if (seeded.switchedOn() > 0) {
            LOG.warnf("/fix was switched on for %d repositories that exist, because both variables are set. %d of them have no"
                    + " build setup, so /fix is refused there until one is made.", seeded.switchedOn(), seeded.withoutSetup());
        }
    }
}
