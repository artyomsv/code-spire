package dev.codespire.orchestrator.work;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Collection;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * Tells the open work-item screens that the factory queue looks different now. The runs, the checks, the drafts and the
 * run workers send no change notice, and a worker that goes silent writes nothing at all, so each pass of
 * {@link FactoryQueue} compares what a person can see with what was there before.
 *
 * <p>A pass looks twice, before it sends and after. A build that ended and the check that took its slot leave the same
 * numbers behind, but a screen may have read the queue between the two.
 *
 * <p>No method here throws: a screen that is late must not stop the sending of work. A notice that failed is sent by a
 * later pass.
 *
 * <p>Each orchestrator compares with its own passes. Two of them tell each change up to twice, and each notice makes
 * every open work-item screen read again.
 */
@ApplicationScoped
public class FactoryQueueNotices {

    private static final Logger LOG = Logger.getLogger(FactoryQueueNotices.class);

    @Inject
    FactoryQueueView view;

    @Inject
    DataSource dataSource;

    /** Null before the first pass, so a restart tells the screens once. */
    private FactoryQueueView.Shown last;

    private boolean isUntold;

    /** The queue as the pass found it, with the counts and the rows that the pass uses itself. */
    synchronized void found(FactorySlots.Usage usage, Collection<FactoryOrder.Pending> pending) {
        try {
            compare(FactoryQueueView.Shown.of(usage, pending));
        } catch (RuntimeException failure) {
            LOG.warnf(failure, "the factory queue could not be compared; the work is still sent");
        }
    }

    /** The pass is over: sends one notice when anything changed since the last one. */
    synchronized void tell() {
        try {
            compare(view.find().shown());
            if (isUntold) {
                send();
                isUntold = false;
            }
        } catch (RuntimeException failure) {
            LOG.warnf(failure, "the screens could not be told about the factory queue; the next pass tries again");
        }
    }

    private void compare(FactoryQueueView.Shown now) {
        // With no worker known the screens show nothing of the queue, whatever its numbers are.
        FactoryQueueView.Shown visible = now.slots() == null ? new FactoryQueueView.Shown(null, 0, 0, now.places()) : now;
        isUntold |= !visible.equals(last);
        last = visible;
    }

    void send() {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("SELECT pg_notify(?, '*')")) {
            ps.setString(1, WorkItemChangeListener.CHANNEL);
            ps.execute();
        } catch (SQLException failure) {
            throw WorkSourceRegistry.database(failure);
        }
    }
}
