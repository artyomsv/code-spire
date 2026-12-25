package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.event.ActivityAttribution;
import dev.codespire.contract.event.IntegrationEvent.RepositoryActivity;
import dev.codespire.contract.event.RepositoryDelivery;
import dev.codespire.contract.event.RepositoryEventKind;
import dev.codespire.contract.port.RawWebhook;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class GitHubActivityAttributionTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final GitHubIngress ingress = new GitHubIngress("TEST-secret", mapper, Set.of("fix"));

    @Test void managedUserLoginKeepsItsEnterpriseShortcode() throws Exception {
        var sender = mapper.createObjectNode().put("type", "User").put("login", "TEST-person_acme");
        assertEquals("TEST-person_acme", review(sender).attribution().login());
        assertNull(review(sender.put("login", "TEST-person_acme_extra")).attribution().login());
        assertNull(review(sender.put("login", "TEST-person_")).attribution().login());
        String limit = "a".repeat(95) + "_acme";
        assertEquals(limit, review(sender.put("login", limit)).attribution().login());
        assertNull(review(sender.put("login", "a" + limit)).attribution().login());
    }

    @Test void missingEventHeaderProducesNoFactoryActivity() throws Exception {
        var raw = new RawWebhook(Map.of(), mapper.writeValueAsBytes(payload("created")));
        assertTrue(ingress.activity(raw).isEmpty());
    }

    @ParameterizedTest
    @CsvSource({"issue_comment, edited", "issue_comment, deleted",
            "pull_request_review_comment, edited", "pull_request_review_comment, deleted"})
    void commentChangesProduceNoFactoryActivity(String event, String action) throws Exception {
        var raw = new RawWebhook(Map.of("X-GitHub-Event", event), mapper.writeValueAsBytes(payload(action)));
        assertTrue(ingress.activity(raw).isEmpty());
    }

    @Test void exactBotTypeDoesNotRequireLoginOrSuffix() throws Exception {
        ObjectNode sender = mapper.createObjectNode().put("id", 71).put("type", "Bot");
        assertTrue(review(sender).attribution().bot());
        sender.put("login", "TEST-scanner");
        assertEquals(new ActivityAttribution(true, "TEST-scanner", "submitted a review"),
                review(sender).attribution());
    }

    @Test void onlyAbsentTypeAllowsSuffixFallback() throws Exception {
        ObjectNode sender = mapper.createObjectNode().put("login", "TEST-scanner[bot]");
        assertTrue(review(sender).attribution().bot());
        assertFalse(review(sender.putNull("type")).attribution().bot());
        for (String type : Set.of("User", "Unknown", "bot", "BOT", "")) {
            assertFalse(review(sender.put("type", type)).attribution().bot(), type);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"TEST-bot", "TEST-app[BOT]", "TEST-app[Bot]", "TEST-app[bot]more",
            "TEST-app[bot] ", "TEST-app[bot]\n"})
    void similarLoginsAreNotEvidence(String login) throws Exception {
        assertFalse(review(mapper.createObjectNode().put("login", login)).attribution().bot());
    }

    @Test void ignoresAuthorsBodiesNamesAndUnsafeLogins() throws Exception {
        RepositoryActivity missing = review(null);
        assertNull(missing.actorId());
        assertEquals(new ActivityAttribution(false, null, "submitted a review"), missing.attribution());
        ObjectNode sender = mapper.createObjectNode().put("id", 71).put("name", "TEST-name[bot]")
                .put("email", "TEST-person@example.invalid").put("token", "TEST-private");
        assertFalse(review(sender).attribution().bot());
        for (String login : Set.of("TEST-person@example.invalid", "TEST name", "https://TEST-private@example.invalid")) {
            assertNull(review(sender.put("login", login)).attribution().login());
        }
    }

    private RepositoryActivity review(ObjectNode sender) throws Exception {
        ObjectNode root = payload("submitted");
        root.remove("sender");
        if (sender != null) root.set("sender", sender);
        return delivered(root, "pull_request_review");
    }

    @ParameterizedTest
    @CsvSource({
            "pull_request_review, submitted, submitted a review",
            "pull_request_review, dismissed, dismissed a review",
            "pull_request_review_comment, created, left an inline comment",
            "issue_comment, created, commented on the pull request",
            "push, ignored, pushed to the branch",
            "pull_request, synchronize, updated the pull request branch",
            "pull_request, edited, edited the pull request",
            "pull_request, closed, closed the pull request"
    })
    void actionsAndSenderSurviveDelivery(String event, String action, String description) throws Exception {
        RepositoryActivity activity = delivered(payload(action), event);
        assertEquals("71", activity.actorId());
        assertEquals(new ActivityAttribution(true, "TEST-app[bot]", description), activity.attribution());
        assertEquals(event.equals("push") ? 0 : 42, activity.prId());
        if (event.equals("pull_request_review")) {
            assertEquals("17", activity.reviewId());
            assertEquals("17", activity.commentId());
            assertEquals("comment", activity.kind());
        }
        if (event.endsWith("_comment")) {
            assertEquals("18", activity.commentId());
            assertTrue(activity.fixCommand());
        }
    }

    private ObjectNode payload(String action) throws Exception {
        return ((ObjectNode) mapper.readTree("""
                {"repository":{"full_name":"TEST-team/TEST-project"},
                 "sender":{"id":71,"login":"TEST-app[bot]"},
                 "pull_request":{"number":42,"user":{"id":72,"type":"Bot","login":"TEST-author[bot]"},
                                 "head":{"ref":"TEST-work","sha":"abc"}},
                 "issue":{"number":42,"pull_request":{}},
                 "review":{"id":17,"state":"COMMENTED","body":"TEST-private[bot]","user":{"type":"Bot"}},
                 "comment":{"id":18,"body":"/fix TEST-private[bot]"},
                 "ref":"refs/heads/TEST-work","after":"abc"}
                """)).put("action", action);
    }

    private RepositoryActivity delivered(ObjectNode root, String event) throws Exception {
        RawWebhook raw = new RawWebhook(Map.of("X-GitHub-Event", event), mapper.writeValueAsBytes(root));
        RepositoryDelivery delivery = new RepositoryDelivery(UUID.randomUUID(), UUID.randomUUID(), 1,
                "github", "https://forge.example.invalid", RepositoryEventKind.FACTORY, "TEST-delivery",
                ingress.activity(raw).getFirst());
        String json = mapper.writeValueAsString(delivery);
        assertFalse(json.contains("TEST-private"));
        assertFalse(json.contains("@example.invalid"));
        RepositoryDelivery decoded = mapper.readValue(json, RepositoryDelivery.class);
        assertEquals(delivery, decoded);
        return assertInstanceOf(RepositoryActivity.class, decoded.event());
    }
}
