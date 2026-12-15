package dev.codespire.runworker;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.health.HealthCheck;
import org.eclipse.microprofile.health.HealthCheckResponse;
import org.eclipse.microprofile.health.Liveness;

import java.time.Duration;

/**
 * Down when this worker has not written its lease heartbeat for longer than the limit ({@link HeartbeatLiveness}).
 *
 * <p>A liveness check and not a readiness one: nothing routes to the run worker, so a worker that is not ready changes
 * nothing, and the datasource check Quarkus adds is readiness only. Kubernetes restarts a pod whose liveness is down.
 * The data names the age and the limit, in seconds, and nothing else.
 */
@Liveness
@ApplicationScoped
public class HeartbeatLivenessCheck implements HealthCheck {

    static final String NAME = "lease-heartbeat";

    @Inject
    HeartbeatLiveness heartbeat;

    @Override
    public HealthCheckResponse call() {
        Duration age = heartbeat.age();
        return HealthCheckResponse.named(NAME)
                .withData("heartbeatAgeSeconds", age.toSeconds())
                .withData("limitSeconds", heartbeat.limit().toSeconds())
                .status(!heartbeat.overLimit(age))
                .build();
    }
}
