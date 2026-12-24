package dev.codespire.scm.gitlab;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.event.ActivityCommand;
import dev.codespire.contract.event.IntegrationEvent;
import dev.codespire.contract.event.IntegrationEvent.RepositoryActivity;
import dev.codespire.worksource.SlashCommand;
import java.util.List;

/** Factory activity from a verified GitLab delivery. */
final class GitLabActivity {
    private final JsonNode root;
    private final JsonNode attributes;
    private final boolean fixes;

    /** The comment behind an activity: its id, and whether it asks for a /fix that runs here. */
    private record Comment(String id, boolean fix) {
        static final Comment NONE = new Comment(null, false);
    }

    /** @param fixes whether this deployment runs /fix */
    GitLabActivity(JsonNode root, boolean fixes) {
        this.root = root;
        this.attributes = root.path("object_attributes");
        this.fixes = fixes;
    }

    List<IntegrationEvent> translate() {
        return switch (root.path("object_kind").asText()) {
            case "push" -> List.of(new RepositoryActivity(GitLabIngress.repo(root), "push", root.path("user_id").asText(null),
                    root.path("ref").asText(null), root.path("after").asText(null), 0, null, null, false));
            case GitLabIngress.MERGE_REQUEST -> mergeRequest();
            case GitLabIngress.NOTE -> note();
            default -> List.of();
        };
    }

    private List<IntegrationEvent> mergeRequest() {
        if (GitLabIngress.fromFork(attributes)) return List.of();
        return switch (attributes.path("action").asText()) {
            case "update", "close", "merge" -> List.of(on(attributes, "push", Comment.NONE));
            case "approved", "unapproved", "approval", "unapproval" -> List.of(on(attributes, "approval", Comment.NONE));
            default -> List.of();
        };
    }

    private List<IntegrationEvent> note() {
        JsonNode merge = root.path("merge_request");
        boolean written = "create".equals(attributes.path("action").asText("create")) && !attributes.path("system").asBoolean(false);
        if (!written || !GitLabIngress.MR_NOTEABLE.equals(attributes.path("noteable_type").asText()) || GitLabIngress.fromFork(merge))
            return List.of();
        String word = SlashCommand.word(attributes.path("note").asText(""));
        Comment comment = new Comment(attributes.path("id").asText(null), fixes && SlashCommand.FIX.equals(word));
        ActivityCommand command = GitLabNoteReaders.unrestricted(root)
                ? ActivityCommand.readByEveryone(word) : ActivityCommand.readBySome(word);
        return List.of(on(merge, "comment", comment).withCommand(command));
    }

    private RepositoryActivity on(JsonNode merge, String kind, Comment comment) {
        return new RepositoryActivity(GitLabIngress.repo(root), kind, root.path("user").path("id").asText(null),
                "refs/heads/" + merge.path("source_branch").asText(""), merge.path("last_commit").path("id").asText(null),
                merge.path("iid").asLong(), null, comment.id(), comment.fix());
    }
}
