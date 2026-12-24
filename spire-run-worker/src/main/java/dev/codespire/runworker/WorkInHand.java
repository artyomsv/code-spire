package dev.codespire.runworker;

import io.quarkus.runtime.ShutdownEvent;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.jboss.logging.Logger;

/**
 * What this worker has in hand: runs, checks, sign-ins and publications. A drain waits until nothing is left
 * (artyomsv/code-spire#678), so work that is not entered here is cut by the stop that follows.
 *
 * <p>Entered before the claim, not after it, so the time that a claim takes counts too. {@link RunRegistry} would not do:
 * it learns of a build only once its unit is made.
 */
@ApplicationScoped
public class WorkInHand {

    private static final Logger LOG = Logger.getLogger(WorkInHand.class);

    /** One lock for this and the flag: no work can pass the flag and not be counted. */
    private final ActiveWork<String> inHand = new ActiveWork<>();

    /** Runs that ended here and whose answer the broker has not taken ({@link UnsentAnswers}). */
    private final Set<String> unsent = new TreeSet<>();

    private boolean isDraining;

    /** @return false in a drain: then nothing was entered, the work must not begin, and there is nothing to leave */
    synchronized boolean enter(String name) {
        if (isDraining) {
            return false;
        }
        inHand.enter(name);
        return true;
    }

    /** For work that is taken in a drain too: a permit ends in minutes, and there may be no other worker to use it. */
    void during(String name, Runnable work) {
        synchronized (this) {
            inHand.enter(name);
        }
        try {
            work.run();
        } finally {
            leave(name);
        }
    }

    synchronized void leave(String name) {
        inHand.leave(name);
    }

    /** Its answer is not sent. A stop now would leave the orchestrator without it until a next worker sends it. */
    synchronized void owe(String runId) {
        unsent.add(runId);
    }

    synchronized void paid(String runId) {
        unsent.remove(runId);
    }

    synchronized Set<String> owed() {
        return Set.copyOf(unsent);
    }

    /** From here on nothing new is entered. It cannot be taken back. */
    synchronized void drain() {
        isDraining = true;
    }

    synchronized boolean isDraining() {
        return isDraining;
    }

    synchronized boolean isEmpty() {
        return inHand.isEmpty() && unsent.isEmpty();
    }

    /**
     * Runs {@code answer} when nothing is in hand, and lets nothing begin meanwhile. So the answer is true when it is given;
     * a permit can still bring work after it.
     *
     * @return whether nothing was in hand
     */
    synchronized boolean whenEmpty(Runnable answer) {
        if (!isEmpty()) {
            return false;
        }
        answer.run();
        return true;
    }

    synchronized List<String> names() {
        List<String> names = new ArrayList<>(inHand.names());
        unsent.forEach(runId -> names.add(runId + " (its answer is not sent)"));
        return List.copyOf(names);
    }

    /** With or without a drain. Before the runs end, because an ended one is no longer in hand. */
    void logLeft(@Observes @Priority(RunWorkerStatusReporter.BEFORE_THE_RUNS_END) ShutdownEvent event) {
        List<String> left = names();
        if (!left.isEmpty()) {
            LOG.warnf("this worker stops with work in hand: %s", String.join(", ", left));
        }
    }
}
