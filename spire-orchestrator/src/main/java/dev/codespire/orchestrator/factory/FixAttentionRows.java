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

    public void collect(Connection c, List<AttentionView> rows) throws SQLException {
        FixReadiness.Sweep sweep = readiness.sweep();
        for (FixSetup setup : FixSetups.switchedOn(c)) {
            problem(sweep, setup).ifPresent(why -> rows.add(new AttentionView(CODE, Severity.WARNING, setup.repository().label(),
                    "/fix is switched on for this repository, but it cannot run. " + why, "/settings/repositories")));
        }
    }

    /** A read that fails says nothing about the repository, and it must not take the other rows of the panel with it. */
    private static Optional<String> problem(FixReadiness.Sweep sweep, FixSetup setup) {
        try {
            return sweep.problem(setup);
        } catch (IllegalStateException fault) {
            LOG.warnf(fault, "Whether /fix can run on %s could not be read", setup.repository().label());
            return Optional.empty();
        }
    }
}
