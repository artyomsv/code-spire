import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.logging.*;
import java.util.regex.Pattern;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.clients.producer.*;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.protocol.Errors;
import org.apache.kafka.common.serialization.*;

// stdin commands are serialized. Only the poll loop ever touches the consumer.
public final class Probe {
    static final TopicPartition TP = new TopicPartition("TEST-restart", 0);
    static final String GROUP = "TEST-restart-group";
    static final ObjectMapper JSON = new ObjectMapper();
    static final Duration LIMIT = Duration.ofSeconds(5);
    static volatile Map<String,Object> observation = Map.of();
    static volatile boolean logging;
    static java.util.function.Consumer<KafkaConsumer<String, String>> check;
    static volatile boolean hold;
    static final Map<String,Long> sent = new java.util.concurrent.ConcurrentHashMap<>();

    static synchronized void emit(String event, Map<String,?> fields) {
        try {
            var row = new LinkedHashMap<String,Object>(fields);
            row.put("event", event);
            row.put("at", Instant.now().toString());
            System.out.println("PROBE " + JSON.writeValueAsString(row));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // Quarkus routes Kafka SLF4J logs to JBoss LogManager. Never export raw text.
    static void captureFetchCodes() {
        var logger = Logger.getLogger("org.apache.kafka.clients.consumer.internals");
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.FINE);
        logger.addHandler(new Handler() {
            final Pattern token = Pattern.compile("\\b[A-Z][A-Z_0-9]+\\b");
            final java.util.logging.Formatter formatter = new SimpleFormatter();
            public void flush() {}
            public void close() {}
            public void publish(LogRecord r) {
                String message = formatter.formatMessage(r);
                if ("TEST-log-check".equals(message)) {
                    logging = true;
                    return;
                }
                if (!r.getLoggerName().contains("Fetch") && !message.toLowerCase(Locale.ROOT).contains("fetch")) return;
                var matches = token.matcher(message);
                while (matches.find()) {
                    try {
                        Errors code = Errors.valueOf(matches.group());
                        if (code != Errors.NONE) emit("fetch", Map.of("code", code.name()));
                    } catch (IllegalArgumentException ignored) { /* Not a Kafka error code. */ }
                }
            }
        });
        org.slf4j.LoggerFactory.getLogger(logger.getName() + ".FetchProbe").debug("TEST-log-check");
    }

    static void poll(String address) {
        var settings = new Properties();
        settings.put("bootstrap.servers", address);
        settings.put("group.id", GROUP);
        settings.put("enable.auto.commit", "false");
        settings.put("auto.offset.reset", "earliest");
        try (var consumer = new KafkaConsumer<String,String>(settings, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(TP.topic()));
            long polls = 0, deliveries = 0, nextReport = 0;
            String marker = "missing";
            long offset = -1;
            boolean holding = false;
            while (true) {
                if (hold && !consumer.assignment().isEmpty()) {
                    consumer.pause(consumer.assignment());
                    if (!holding) emit("held", Map.of());
                    holding = true;
                } else if (!hold && holding) {
                    consumer.resume(consumer.paused());
                    holding = false;
                    emit("released", Map.of());
                }
                var records = consumer.poll(Duration.ofMillis(500));
                polls++;
                for (var record : records) {
                    deliveries++;
                    marker = record.value() != null && record.value().matches("TEST-[0-9]+-(before|queued|after)")
                            ? record.value() : "unexpected";
                    offset = record.offset();
                    var start = sent.get(marker);
                    emit("received", Map.of("marker", marker, "offset", offset,
                            "deliveryMs", start == null ? "missing" : (System.nanoTime() - start) / 1e6));
                    try {
                        consumer.commitSync(Map.of(TP, new OffsetAndMetadata(offset + 1)), LIMIT);
                    } catch (Exception e) {
                        emit("commitError", Map.of("type", e.getClass().getSimpleName()));
                    }
                }
                if (check != null) check.accept(consumer);
                var state = new LinkedHashMap<String,Object>();
                state.put("observed", Instant.now().toString());
                state.put("polls", polls);
                state.put("deliveries", deliveries);
                state.put("marker", marker);
                state.put("offset", offset);
                boolean assigned = consumer.assignment().contains(TP);
                state.put("assigned", assigned);
                state.put("position", "missing");
                if (assigned) {
                    try {
                        state.put("position", consumer.position(TP, Duration.ZERO));
                    } catch (org.apache.kafka.common.errors.TimeoutException ignored) {}
                }
                observation = state;
                long now = System.nanoTime();
                if (!records.isEmpty() || nextReport == 0 || now - nextReport >= 0) {
                    emit("poll", state);
                    nextReport = now + TimeUnit.SECONDS.toNanos(5);
                }
            }
        } catch (Throwable e) {
            emit("consumerFailure", Map.of("type", e.getClass().getSimpleName()));
            System.exit(2);
        }
    }

    static <T> Object read(KafkaFuture<T> result, java.util.function.Function<T,Object> convert) {
        try {
            return convert.apply(result.get(4, TimeUnit.SECONDS));
        } catch (Exception e) {
            return "missing";
        }
    }

    static void snapshot(Admin admin) {
        var end = admin.listOffsets(Map.of(TP, OffsetSpec.latest())).partitionResult(TP);
        var committed = admin.listConsumerGroupOffsets(GROUP).partitionsToOffsetAndMetadata();
        var group = admin.describeConsumerGroups(List.of(GROUP)).describedGroups().get(GROUP);
        var row = new LinkedHashMap<String,Object>();
        row.put("end", read(end, v -> v.offset()));
        row.put("committed", read(committed, v -> v.get(TP).offset()));
        row.put("group", read(group, v -> v.groupState().name()));
        row.put("membersAssigned", read(group, v -> v.members().stream()
                .filter(m -> m.assignment().topicPartitions().contains(TP)).count()));
        row.putAll(observation);
        emit("snapshot", row);
    }

    public static void main(String[] args) throws Exception {
        captureFetchCodes();
        var config = Map.<String,Object>of("bootstrap.servers", args[0], "default.api.timeout.ms", 3500,
                "request.timeout.ms", 3000);
        var admin = Admin.create(config);
        var producer = new KafkaProducer<String,String>(Map.of("bootstrap.servers", args[0],
                "acks", "all", "max.block.ms", 10000, "delivery.timeout.ms", 15000, "request.timeout.ms", 5000),
                new StringSerializer(), new StringSerializer());
        var input = new BufferedReader(new InputStreamReader(System.in));
        var source = KafkaConsumer.class.getProtectionDomain().getCodeSource().getLocation();
        var version = new Properties();
        try (var stream = KafkaConsumer.class.getResourceAsStream("/kafka/kafka-version.properties")) {
            if (stream != null) version.load(stream);
        }
        emit("started", Map.of("client", new java.io.File(source.toURI()).getName(),
                "version", version.getProperty("version", "unknown"), "fetchLogging", logging));
        for (String command; (command = input.readLine()) != null;) {
            try {
                switch (command) {
                    case "init" -> {
                        admin.createTopics(List.of(new NewTopic(TP.topic(), 1, (short)1))).all().get(5, TimeUnit.SECONDS);
                        Thread.ofPlatform().daemon().start(() -> poll(args[0]));
                        emit("initialized", Map.of());
                    }
                    case "hold" -> hold = true;
                    case "release" -> hold = false;
                    case "sample" -> snapshot(admin);
                    default -> {
                        if (!command.startsWith("TEST-")) throw new IllegalArgumentException();
                        sent.put(command, System.nanoTime());
                        var ack = producer.send(new ProducerRecord<>(TP.topic(), TP.partition(), null, command))
                                .get(16, TimeUnit.SECONDS);
                        emit("published", Map.of("marker", command, "offset", ack.offset()));
                    }
                }
            } catch (Exception e) {
                emit("failed", Map.of("type", e.getClass().getSimpleName()));
            }
        }
        System.exit(0);
    }
}
