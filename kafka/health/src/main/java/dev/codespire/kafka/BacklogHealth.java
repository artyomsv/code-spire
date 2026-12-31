package dev.codespire.kafka;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.TreeMap;
import org.apache.kafka.clients.consumer.Consumer;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.health.HealthCheck;
import org.eclipse.microprofile.health.HealthCheckResponse;
import org.eclipse.microprofile.health.Liveness;

@Liveness
@ApplicationScoped
public class BacklogHealth implements HealthCheck, FetchMonitor.Observer {
    static final long TIMEOUT = Duration.ofMinutes(1).toNanos();

    @ConfigProperty(name = "quarkus.application.name")
    String service;

    @Inject Instance<FetchMonitor.Drain> drain;

    @Override
    public FetchRecovery.Observations forReader(String channel, Consumer<?, ?> client) {
        var tracker = DeliveryTracker.find(client);
        if (tracker == null) {
            return FetchRecovery.NONE;
        }
        tracker.channel(channel, drain.isResolvable() ? drain.get() : null);
        return tracker;
    }

    @Override
    public HealthCheckResponse call() {
        var stalls = new TreeMap<String, Long>();
        DeliveryTracker.READERS.values().forEach(reader -> reader.stalls(stalls));
        var response = HealthCheckResponse.named("Kafka unread backlog").status(stalls.isEmpty());
        if (!stalls.isEmpty()) {
            response.withData("service", service);
            stalls.forEach((key, seconds) -> response.withData(key + "/elapsedSeconds", seconds.longValue()));
        }
        return response.build();
    }
}
