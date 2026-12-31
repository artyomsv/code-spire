package dev.codespire.kafka;

import jakarta.enterprise.context.ApplicationScoped;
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

    @Override
    public FetchRecovery.Observations forReader(String channel, Consumer<?, ?> client) {
        for (var metric : client.metrics().keySet()) {
            var id = metric.tags().get("client-id");
            var tracker = id == null ? null : DeliveryTracker.READERS.get(id);
            if (tracker != null) {
                tracker.channel(channel);
                return tracker;
            }
        }
        return FetchRecovery.NONE;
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
