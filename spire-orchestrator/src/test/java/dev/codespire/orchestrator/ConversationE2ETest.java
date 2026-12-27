package dev.codespire.orchestrator;

import io.quarkus.test.security.TestSecurity;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.IntegrationEvent;
import dev.codespire.contract.scm.Author;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.orchestrator.factory.TestPoolKeys;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Split test for the conversational loop (orchestrator half): an EXPLAIN-level provider + an owned thread,
 * a human reply on cs.integration, and the orchestrator must emit an AnswerFollowUp on cs.commands. Mirrors
 * {@link OrchestratorChoreographyTest} — the test plays gateway (publishes AuthorReplied) and asserts the
 * orchestrator's command. The worker half (FollowUpPosted) belongs to the review-worker deployable's tests.
 */
@QuarkusTest
@TestSecurity(user = "test-admin", roles = {"spire-viewer", "spire-admin"})
class ConversationE2ETest {

    private static final RepoRef REPO = new RepoRef("convo-ws", "convo-repo");
    private static final String REVIEW_ID = "review::convo-ws/convo-repo#5";
    private static final String THREAD_REF = "100";

    @ConfigProperty(name = "kafka.bootstrap.servers")
    String bootstrapServers;

    @Inject
    ObjectMapper mapper;

    @Inject
    DataSource dataSource;

    @Inject
    dev.codespire.orchestrator.provider.ProviderRegistry providers;

    @Inject
    dev.codespire.orchestrator.llm.LlmProviderRegistry llmProviders;

    @Inject
    dev.codespire.orchestrator.llm.LlmModelRegistry llmModels;

    @Inject
    dev.codespire.orchestrator.settings.AppSettingRepository appSettings;

    @Inject dev.codespire.orchestrator.repository.RepositoryRegistry repositories;
    @Inject dev.codespire.orchestrator.readmodel.ReviewProjection reviewProjection;
    private UUID repositoryId;
    private KafkaProducer<String, String> producer;
    private String delivery(IntegrationEvent event) throws Exception {
        return mapper.writeValueAsString(new dev.codespire.contract.event.RepositoryDelivery(repositoryId,
                null, 0, "github", "https://api.github.com", dev.codespire.contract.event.RepositoryEventKind.REVIEWER,
                UUID.randomUUID().toString(), event));
    }

    @BeforeEach
    void seed() throws Exception {
        // EXPLAIN provider on the reply's workspace, empty allowlist (answers everyone), a bot id that is
        // NOT the reply author (so the ADR-013 self-loop guard doesn't drop it).
        var account = providers.create(new dev.codespire.orchestrator.provider.ProviderInput(
                    "convo", "github", "https://api.github.com", "bearer", null, "tok",
                    "bot-account-1", true, List.of(), null, "EXPLAIN"));
        var input = new dev.codespire.orchestrator.repository.RepositoryInput("github", "https://api.github.com",
                REPO.workspace(), REPO.slug(), true, UUID.fromString(account.id()), null);
        var existing = repositories.find("github", "https://api.github.com", REPO.workspace(), REPO.slug());
        repositoryId = existing.isPresent() ? repositories.update(existing.get().id(), existing.get().revision(), input).id()
                : repositories.create(input).id();
        reviewProjection.claimRepository(REVIEW_ID, repositoryId, REPO, 5);

        // planFollowUp needs a default LLM provider to pack a credential (else it skips). The model
        // must also be catalogued — the registry now refuses to create a provider naming one it
        // cannot price. UNMETERED, since this is a fake test model, not a real vendor.
        if (llmModels.list().stream().noneMatch(m -> m.name().equals("TEST-MODEL"))) {
            llmModels.create(new dev.codespire.orchestrator.llm.LlmModelInput(
                    "openai", "TEST-MODEL", "TEST-MODEL", "UNMETERED", java.util.Map.of(),
                    null, null, null, null, true, java.util.List.of()));
        }
        if (llmProviders.resolveDefault().isEmpty()) {
            llmProviders.create(new dev.codespire.orchestrator.llm.LlmProviderInput(
                    "test-llm", "openai", "http://localhost", "sk-test", 0.2, null, true, true, "TEST-MODEL"));
        }
        TestPoolKeys.ensureUsable(llmProviders.resolveDefault().orElseThrow().id());
        // The model lives beside the provider (llm.default-model). Written directly, so a default another suite left of
        // another vendor still reviews with this catalogued model, as a gateway setup does.
        appSettings.set(dev.codespire.orchestrator.llm.LlmDefaultModel.KEY, "TEST-MODEL");
        // Mark the thread as bot-owned (scope A) so the reply is in-scope.
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO review_thread (review_id, thread_ref, is_ours) VALUES (?, ?, TRUE) "
                             + "ON CONFLICT (review_id, thread_ref) DO UPDATE SET is_ours = TRUE")) {
            ps.setString(1, REVIEW_ID);
            ps.setString(2, THREAD_REF);
            ps.executeUpdate();
        }
    }

    @AfterEach
    void closeProducer() {
        if (producer != null) {
            producer.close();
        }
    }

    @Test
    void replyInOwnedThreadYieldsAnswerFollowUp() throws Exception {
        IntegrationEvent reply = new IntegrationEvent.AuthorReplied(
                REPO, 5, REVIEW_ID, new ThreadRef(THREAD_REF), "200", "why is this a bug?",
                Author.of("human-account-1", "octocat", "Octo Cat"));
        produce(reply);

        String command = awaitCommand("\"type\":\"AnswerFollowUp\"", REVIEW_ID);
        assertNotNull(command, "an AnswerFollowUp must be emitted for a reply in an owned EXPLAIN thread");
        assertTrue(command.contains("\"threadRef\""), "the AnswerFollowUp must carry the thread ref");
    }

    private void produce(IntegrationEvent event) throws Exception {
        if (producer == null) {
            Properties props = new Properties();
            props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
            props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
            props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
            producer = new KafkaProducer<>(props);
        }
        String json = delivery(event);
        producer.send(new ProducerRecord<>("cs.repository-integration", REVIEW_ID, json)).get();
    }

    /** Polls cs.commands for a record matching both markers (robust to other tests' traffic on the topic). */
    private String awaitCommand(String typeMarker, String reviewIdMarker) {
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());

        long deadline = System.currentTimeMillis() + 30_000;
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props)) {
            consumer.subscribe(List.of("cs.commands"));
            while (System.currentTimeMillis() < deadline) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
                    if (record.value().contains(typeMarker) && record.value().contains(reviewIdMarker)) {
                        return record.value();
                    }
                }
            }
        }
        return null;
    }
}
