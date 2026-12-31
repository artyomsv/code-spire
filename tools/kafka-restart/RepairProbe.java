import dev.codespire.kafka.FetchRecovery;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.KafkaConsumer;

/** Same client, group and poll loop as the baseline, with the services' fetch recovery enabled. */
public final class RepairProbe {
    private final FetchRecovery recovery = new FetchRecovery();
    private long next;

    void check(KafkaConsumer<String, String> reader) {
        long now = System.nanoTime();
        if (next != 0 && now - next < 0) return;
        next = now + TimeUnit.SECONDS.toNanos(5);
        try {
            int count = recovery.sample(reader, now, () -> false);
            if (count > 0) Probe.emit("refresh", Map.of("partitions", count));
        } catch (RuntimeException unavailable) {
            Probe.emit("sampleFailure", Map.of("type", unavailable.getClass().getSimpleName()));
        }
    }

    public static void main(String[] args) throws Exception {
        Probe.check = new RepairProbe()::check;
        Probe.main(args);
    }
}
