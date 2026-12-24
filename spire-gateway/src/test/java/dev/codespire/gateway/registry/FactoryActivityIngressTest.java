package dev.codespire.gateway.registry;

import dev.codespire.contract.event.ActivityAttribution;
import dev.codespire.contract.event.IntegrationEvent;
import dev.codespire.contract.event.IntegrationEvent.RepositoryActivity;
import dev.codespire.contract.event.RepositoryEventKind;
import dev.codespire.gateway.IntegrationPublisher;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
class FactoryActivityIngressTest {
    @Inject WebhookRepoRegistry registry;

    private final List<IntegrationEvent> events = new CopyOnWriteArrayList<>();

    @Test void onlyVerifiedFactoryReviewsDeliverSenderAttribution() throws Exception {
        capturePublishedEvents();
        WebhookRepoSecret hook = registry.create(new WebhookRepoInput("github", "repo", "TEST-activity/repo",
                true, "https://api.github.com", UUID.randomUUID(), RepositoryEventKind.FACTORY, null));
        try {
            post(hook, "TEST-wrong-secret", "Bot").then().statusCode(401);
            assertTrue(events.isEmpty());
            post(hook, hook.secret(), "Bot").then().statusCode(202);
            post(hook, hook.secret(), "User").then().statusCode(202);
            assertEquals(2, events.size());
            RepositoryActivity bot = assertInstanceOf(RepositoryActivity.class, events.getFirst());
            assertEquals("71", bot.actorId());
            assertEquals("17", bot.reviewId());
            assertEquals(new ActivityAttribution(true, "TEST-app", "submitted a review"), bot.attribution());
            RepositoryActivity person = assertInstanceOf(RepositoryActivity.class, events.getLast());
            assertEquals(new ActivityAttribution(false, "TEST-app", "submitted a review"), person.attribution());
        } finally {
            registry.delete(UUID.fromString(hook.repo().id()));
        }
    }

    private io.restassured.response.Response post(WebhookRepoSecret hook, String secret, String type) throws Exception {
        byte[] body = """
                {"action":"submitted","repository":{"full_name":"TEST-activity/repo"},
                 "sender":{"id":71,"login":"TEST-app","type":"%s"},
                 "pull_request":{"number":42,"user":{"type":"Bot"},"head":{"ref":"TEST-work","sha":"abc"}},
                 "review":{"id":17,"state":"COMMENTED","body":"TEST-app[bot]"}}
                """.formatted(type).getBytes(StandardCharsets.UTF_8);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return given().header("X-GitHub-Event", "pull_request_review")
                .header("X-Hub-Signature-256", "sha256=" + HexFormat.of().formatHex(mac.doFinal(body)))
                .body(body).post("/webhooks/github/" + hook.repo().webhookKey());
    }

    private void capturePublishedEvents() {
        QuarkusMock.installMockForType(new IntegrationPublisher() {
            @Override
            public boolean publishAllAwait(WebhookRepoRegistry.Resolved registration, List<IntegrationEvent> batch,
                                           String deliveryId) {
                events.addAll(batch);
                return true;
            }
        }, IntegrationPublisher.class);
    }
}
