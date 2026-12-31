package dev.codespire.runworker;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunReviewArtifact;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.kafka.KafkaCompanionResource;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.MemberDescription;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.GroupIdNotFoundException;
import org.apache.kafka.common.serialization.StringSerializer;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A worker with {@code SPIRE_RUN_BUILD_LANE=off} starts, runs reviews, and is no member of the build lane's consumer
 * group, so Kafka can give it no build. The membership is asserted rather than a command that goes unread: a
 * command may also go unread for a while because the group is not assigned yet.
 */
@QuarkusTest
@QuarkusTestResource(KafkaCompanionResource.class)
@TestProfile(BuildLaneOffDeliveryTest.LaneOff.class)
class BuildLaneOffDeliveryTest {

    public static class LaneOff implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("spire.run.build-lane", "off");
        }
    }

    @ConfigProperty(name = "kafka.bootstrap.servers")
    String bootstrapServers;

    @jakarta.inject.Inject
    io.smallrye.reactive.messaging.kafka.KafkaClientService clients;

    private final CountDownLatch reviewed = new CountDownLatch(1);

    @BeforeEach
    void noticeTheReview() {
        QuarkusMock.installMockForType(new RunLauncher() {
            @Override
            public RunResult launchReview(RunCommand.ExecuteReviewRun review, RunObserver observer) {
                reviewed.countDown();
                return new RunReviewArtifact(review.runId(), review.review(), "TEST-findings", false, null, 1, List.of());
            }
        }, RunLauncher.class);
    }

    @Test
    void theWorkerRunsReviewsAndNeverJoinsTheBuildLane() throws Exception {
        assertTrue(clients.getConsumers(RunAckBudget.WORK_CHANNEL).isEmpty());
        assertFalse(clients.getConsumers(RunAckBudget.CONTROL_CHANNEL).isEmpty());
        send(ReviewLaneDeliveryTest.command());
        assertTrue(reviewed.await(60, TimeUnit.SECONDS), "the review lane still runs");

        assertFalse(members("spire-run-worker-reviews").isEmpty(), "guards the guard: a served lane has a member");
        assertEquals(List.of(), remainingMembers("spire-run-worker"), "the build lane's group has no member");
    }

    /**
     * Another test's application may have used this broker, and its member stays until the broker drops its session. A
     * lane that is really served keeps its member however long this waits.
     */
    private List<MemberDescription> remainingMembers(String group) throws Exception {
        Instant until = Instant.now().plusSeconds(60);
        List<MemberDescription> members = List.copyOf(members(group));
        while (!members.isEmpty() && Instant.now().isBefore(until)) {
            Thread.sleep(500);
            members = List.copyOf(members(group));
        }
        return members;
    }

    private void send(RunCommand command) throws Exception {
        try (KafkaProducer<String, String> producer = new KafkaProducer<>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers,
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class))) {
            producer.send(new ProducerRecord<>("cs.review-runs", command.runId(),
                    new ObjectMapper().writeValueAsString(command))).get(15, TimeUnit.SECONDS);
        }
    }

    /** The group's live members; a group nobody ever joined does not exist, and newer brokers say so. */
    private Collection<MemberDescription> members(String group) throws Exception {
        try (AdminClient admin = AdminClient.create(Map.of(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers))) {
            return admin.describeConsumerGroups(List.of(group)).describedGroups().get(group)
                    .get(15, TimeUnit.SECONDS).members();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof GroupIdNotFoundException) {
                return List.of();
            }
            throw e;
        }
    }
}
