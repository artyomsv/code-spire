package dev.codespire.orchestrator.factory;

import dev.codespire.contract.attention.AttentionView;
import dev.codespire.contract.attention.AttentionView.Severity;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

/**
 * One attention row for each repository whose {@code /fix} is switched on and would be refused
 * (artyomsv/code-spire#625). It goes when the cause is repaired or the switch is turned off.
 *
 * <p>What passes by itself has no row here, see {@link FixReadiness}: the message must not move while its cause stays.
 */
@ApplicationScoped
public class FixAttentionRows {

    public static final String CODE = "FIX_CANNOT_RUN";

    private static final Logger LOG = Logger.getLogger(FixAttentionRows.class);

    @Inject
    FixReadiness readiness;

    /** Never throws: the panel is evaluated whole, so a fault here would hide every other warning too. */
    public void collect(Connection c, List<AttentionView> rows) {
        try {
            FixReadiness.Sweep sweep = readiness.sweep();
            for (FixSetup setup : FixSetups.switchedOn(c)) {
                problem(sweep, setup).ifPresent(why -> rows.add(new AttentionView(CODE, Severity.WARNING, setup.repository().label(),
                        "/fix is switched on for this repository, but it cannot run. " + why, "/settings/repositories")));
            }
        } catch (SQLException | RuntimeException fault) {
            LOG.warn("The attention rows of /fix were skipped, because they could not be read", fault);
        }
    }

    /** A read that fails says nothing about the repository, and the next repository is still asked. */
    private static Optional<String> problem(FixReadiness.Sweep sweep, FixSetup setup) {
        try {
            return sweep.problem(setup);
        } catch (IllegalStateException fault) {
            LOG.warnf(fault, "Whether /fix can run on %s could not be read", setup.repository().label());
            return Optional.empty();
        }
    }
}
