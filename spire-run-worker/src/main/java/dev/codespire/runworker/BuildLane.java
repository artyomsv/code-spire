package dev.codespire.runworker;

import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.interceptor.Interceptor;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.util.Locale;

/**
 * Whether this worker serves the build lane ({@code cs.run-commands}): specification and plan runs, builds, {@code /fix}
 * and verifies.
 *
 * <p>Every run worker reads that topic in one consumer group, so beside a worker that can build, one that cannot would
 * take some of the builds and refuse them. {@code off} is for that second worker: the channel is disabled
 * ({@code application.yml}), and {@link WorkVerifyWorker#recover} judges nobody's verifies.
 */
@ApplicationScoped
public class BuildLane {

    static final String VARIABLE = "SPIRE_RUN_BUILD_LANE";

    /** The messaging channels start at {@code LIBRARY_BEFORE}. */
    private static final int BEFORE_THE_CHANNELS = Interceptor.Priority.LIBRARY_BEFORE - 10;

    private static final Logger LOG = Logger.getLogger(BuildLane.class);

    @ConfigProperty(name = "spire.run.build-lane")
    String setting;

    /** Before the messaging channels start: the channel reads "yes" as on, and would take a run before the refusal. */
    void check(@Observes @Priority(BEFORE_THE_CHANNELS) StartupEvent event) {
        if (!isOn()) {
            LOG.infof("%s is off: this worker runs reviews only. With no other run worker, a build, a specification or a"
                    + " plan waits in the queue and nothing refuses it.", VARIABLE);
        }
    }

    /** @throws IllegalStateException for a value that is neither on nor off, which refuses startup */
    boolean isOn() {
        String value = setting == null ? "" : setting.strip().toLowerCase(Locale.ROOT);
        return switch (value) {
            case "on" -> true;
            case "off" -> false;
            default -> throw new IllegalStateException(VARIABLE + " (spire.run.build-lane) is \"" + value
                    + "\"; set it to on, or to off for a worker beside another one that builds.");
        };
    }
}
