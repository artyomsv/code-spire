package dev.codespire.scm.bitbucket;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.event.ActivityCommand;
import dev.codespire.contract.event.IntegrationEvent;
import dev.codespire.contract.event.IntegrationEvent.RepositoryActivity;
import dev.codespire.worksource.SlashCommand;
import java.util.ArrayList;
import java.util.List;

/** Factory activity from a verified Bitbucket Cloud delivery. Every reader of a pull request can read its comments. */
final class BitbucketActivity {
    private final JsonNode root;
    private final boolean fixes;

    /** The comment behind an activity: its id, and whether it asks for a /fix that runs here. */
    private record Comment(String id, boolean fix) {
        static final Comment NONE = new Comment(null, false);
    }

    /** @param fixes whether this deployment runs /fix */
    BitbucketActivity(JsonNode root, boolean fixes) {
        this.root = root;
        this.fixes = fixes;
    }

    List<IntegrationEvent> translate(String event) {
        if (event == null) return List.of();
        return switch (event) {
            case "repo:push" -> pushes();
            case "pullrequest:updated", "pullrequest:fulfilled", "pullrequest:rejected" -> onPull("push");
            case "pullrequest:approved", "pullrequest:unapproved" -> onPull("approval");
            case "pullrequest:comment_created" -> comment();
            default -> List.of();
        };
    }

    private List<IntegrationEvent> pushes() {
        List<IntegrationEvent> result = new ArrayList<>();
        for (JsonNode change : root.path("push").path("changes")) {
            JsonNode branch = change.path("new").isNull() ? change.path("old") : change.path("new");
            if (!"branch".equals(branch.path("type").asText())) continue;
            result.add(new RepositoryActivity(BitbucketCloudIngress.repo(root), "push", uuid(),
                    "refs/heads/" + branch.path("name").asText(""),
                    change.path("new").path("target").path("hash").asText(null), 0, null, null, false));
        }
        return List.copyOf(result);
    }

    private List<IntegrationEvent> onPull(String kind) {
        return fromFork() ? List.of() : List.of(activity(kind, uuid(), Comment.NONE));
    }

    private List<IntegrationEvent> comment() {
        if (fromFork()) return List.of();
        String word = SlashCommand.word(root.path("comment").path("content").path("raw").asText(""));
        Comment comment = new Comment(root.path("comment").path("id").asText(null), fixes && SlashCommand.FIX.equals(word));
        return List.of(activity("comment", accountId(), comment).withCommand(ActivityCommand.readByEveryone(word)));
    }

    private RepositoryActivity activity(String kind, String actor, Comment comment) {
        JsonNode pull = root.path("pullrequest");
        JsonNode source = pull.path("source");
        return new RepositoryActivity(BitbucketCloudIngress.repo(root), kind, actor,
                "refs/heads/" + source.path("branch").path("name").asText(""),
                source.path("commit").path("hash").asText(null), pull.path("id").asLong(), null, comment.id(), comment.fix());
    }

    private boolean fromFork() {
        String target = root.path("repository").path("uuid").asText("");
        return !target.equals(root.path("pullrequest").path("source").path("repository").path("uuid").asText(""));
    }

    private String uuid() {
        return root.path("actor").path("uuid").asText(null);
    }

    /**
     * The id that a command is authorized by: a permission read, the /fix list and the registered bot account all hold
     * the account id, and none of them knows the uuid. An app user can have no account id; its uuid authorizes nothing.
     */
    private String accountId() {
        return root.path("actor").path("account_id").asText(uuid());
    }
}
