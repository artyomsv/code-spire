package dev.codespire.orchestrator.factory;

import jakarta.enterprise.context.ApplicationScoped;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jboss.logging.Logger;

/**
 * Sends the stored cancels soon, in a thread of its own. Whoever makes one due may be the consumer of the run results or the
 * factory's queue, and neither may wait for the control topic (artyomsv/code-spire#678).
 */
@ApplicationScoped
public class RunCancelWaker {

    private static final Logger LOG = Logger.getLogger(RunCancelWaker.class);

    /** Set while a sweep is still to begin: that one sees everything which is due now. */
    private final AtomicBoolean isAsked = new AtomicBoolean();

    private final Object oneAtATime = new Object();

    /** The caller has committed what is due. It returns at once. */
    public void soon(Runnable sweep) {
        if (isAsked.compareAndSet(false, true)) {
            Thread.ofVirtual().name("run-cancel-sweep").start(() -> begin(sweep));
        }
    }

    private void begin(Runnable sweep) {
        synchronized (oneAtATime) {
            isAsked.set(false); // Before the rows are read: what is due after that asks again.
            try {
                sweep.run();
            } catch (RuntimeException failure) {
                LOG.warn("the stored cancels could not be sent now; the next sweep tries again", failure);
            }
        }
    }
}
