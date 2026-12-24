package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.event.ActivityAttribution;
import dev.codespire.contract.event.ActivityCommand;
import dev.codespire.contract.event.IntegrationEvent;
import dev.codespire.contract.event.IntegrationEvent.RepositoryActivity;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.worksource.SlashCommand;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Factory activity from a verified delivery. Only the root sender identifies the actor. GitHub has no comment that only
 * some readers of the pull request can read.
 */
final class GitHubActivity {
    private static final Pattern LOGIN = Pattern.compile(
            "(?=[A-Za-z0-9_-]{1,100}(?:\\[|$))[A-Za-z0-9][A-Za-z0-9-]*(?:_[A-Za-z0-9]+)?(?:\\[bot\\])?");

    private final JsonNode root;
    private final GitHubIngress ingress;

    GitHubActivity(JsonNode root, GitHubIngress ingress) {
        this.root = root;
        this.ingress = ingress;
    }

    List<IntegrationEvent> translate(String event) {
        if (event == null) return List.of();
        String action = root.path("action").asText();
        return switch (event) {
            case "push" -> List.of(new RepositoryActivity(repo(), "push", actorId(), root.path("ref").asText(""),
                    root.path("after").asText(null), 0, null, null, false)
                    .withAttribution(attribution("pushed to the branch")));
            case "pull_request" -> pullRequest(action);
            case "pull_request_review" -> review(action);
            case "issue_comment" -> root.path("issue").has("pull_request")
                    ? comment(action, root.path("issue"), "commented on the pull request") : List.of();
            case "pull_request_review_comment" -> comment(action, root.path("pull_request"), "left an inline comment");
            default -> List.of();
        };
    }

    private List<IntegrationEvent> pullRequest(String action) {
        JsonNode pull = root.path("pull_request");
        return switch (action) {
            case "edited" -> List.of(onPull("push", null).withAttribution(attribution("edited the pull request")));
            case "synchronize" -> List.of(onPull("push", null)
                    .withAttribution(attribution("updated the pull request branch")));
            case "closed" -> pull.path("merged").asBoolean(false)
                    ? List.of(onPull("merged", null).withMergedBy(pull.path("merged_by").path("id").asText(null))
                            .withAttribution(attribution("merged the pull request")))
                    : List.of(onPull("closed", null).withAttribution(attribution("closed the pull request")));
            default -> List.of();
        };
    }

    /**
     * GitHub also reports each inline comment, a reply in a thread included, as a submitted review in state
     * {@code commented} without a body. The comment has its own delivery, which carries its command or its takeover, so
     * the empty review says nothing more: read as a comment it would pause the work that a {@code /fix} asks for.
     */
    private List<IntegrationEvent> review(String action) {
        if (!"submitted".equals(action) && !"dismissed".equals(action)) return List.of();
        JsonNode review = root.path("review");
        String kind = "commented".equalsIgnoreCase(review.path("state").asText()) ? "comment" : "approval";
        String body = review.path("body").asText("");
        boolean submittedComment = "submitted".equals(action) && "comment".equals(kind);
        if (submittedComment && body.isBlank()) return List.of();
        String description = "submitted".equals(action) ? "submitted a review" : "dismissed a review";
        return List.of(onPull(kind, review.path("id").asText(null)).withAttribution(attribution(description))
                .withCommand(submittedComment ? ActivityCommand.readByEveryone(SlashCommand.word(body)) : null));
    }

    private RepositoryActivity onPull(String kind, String reviewId) {
        JsonNode pull = root.path("pull_request");
        JsonNode head = pull.path("head");
        return new RepositoryActivity(repo(), kind, actorId(), "refs/heads/" + head.path("ref").asText(""),
                head.path("sha").asText(null), pull.path("number").asLong(), reviewId,
                "comment".equals(kind) ? reviewId : null, false);
    }

    private List<IntegrationEvent> comment(String action, JsonNode target, String description) {
        if (!"created".equals(action)) return List.of();
        JsonNode comment = root.path("comment");
        String body = comment.path("body").asText("");
        return List.of(new RepositoryActivity(repo(), "comment", actorId(), null, null, target.path("number").asLong(),
                null, comment.path("id").asText(null), ingress.isFixCommand(body))
                .withAttribution(attribution(description)).withCommand(ActivityCommand.readByEveryone(SlashCommand.word(body))));
    }

    private RepoRef repo() {
        return GitHubIngress.repo(root);
    }

    private String actorId() {
        return root.path("sender").path("id").asText(null);
    }

    private ActivityAttribution attribution(String description) {
        JsonNode sender = root.path("sender");
        String login = sender.path("login").textValue();
        if (login != null && !LOGIN.matcher(login).matches()) login = null;
        JsonNode type = sender.path("type");
        boolean bot = "Bot".equals(type.textValue())
                || (type.isMissingNode() && login != null && login.endsWith("[bot]"));
        return new ActivityAttribution(bot, login, description);
    }
}
