package dev.codespire.runworker;

import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.interceptor.Interceptor;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

/**
 * How many factory runs this worker has in hand at once. A specification, a plan, a build, a {@code /fix} and a check
 * each take one slot, and a slot is free again when its run ends. The review lane has its own.
 *
 * <p>The number is the size of the messaging pool {@code build-runs} ({@code application.yml}), which
 * {@link RunDispatcher} runs on.
 */
@ApplicationScoped
public class BuildSlots {

    static final String VARIABLE = "SPIRE_RUN_BUILD_CONCURRENCY";

    /** The messaging channels start at {@code LIBRARY_BEFORE}. */
    private static final int BEFORE_THE_CHANNELS = Interceptor.Priority.LIBRARY_BEFORE - 10;

    private static final Logger LOG = Logger.getLogger(BuildSlots.class);

    @ConfigProperty(name = "spire.run.build-concurrency")
    String setting;

    @ConfigProperty(name = "smallrye.messaging.worker.review-runs.max-concurrency")
    int reviewSlots;

    @Inject
    BuildLane buildLane;

    @Inject
    WorkInHand hand;

    /** Before the messaging channels start, so a worker with a wrong number takes no run. */
    void check(@Observes @Priority(BEFORE_THE_CHANNELS) StartupEvent event) {
        LOG.info(announcement());
    }

    String announcement() {
        int slots = slotsOf(setting);
        return "run slots of this worker: " + reviewSlots + " for reviews (SPIRE_RUN_REVIEW_CONCURRENCY), "
                + (buildLane.isOn() ? slots + " for factory runs (" + VARIABLE + ")"
                        : "none for factory runs (" + BuildLane.VARIABLE + " is off)");
    }

    /** How many factory runs this worker takes at once: none with its build lane off, and none in a drain. */
    int offered() {
        return buildLane.isOn() && !hand.isDraining() ? slotsOf(setting) : 0;
    }

    /** @throws IllegalStateException for anything but a whole number of at least 1, which refuses startup */
    static int slotsOf(String setting) {
        String value = setting == null ? "" : setting.strip();
        try {
            int slots = Integer.parseInt(value);
            if (slots >= 1) {
                return slots;
            }
        } catch (NumberFormatException notANumber) {
            // Refused below, with the same words as a number that is too small.
        }
        throw new IllegalStateException(VARIABLE + " (spire.run.build-concurrency) is \"" + value
                + "\"; set it to how many factory runs this worker may have at once, 1 or more.");
    }
}
