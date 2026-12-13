package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.IntegrationEvent;
import dev.codespire.contract.event.IntegrationEvent.AuthorReplied;
import dev.codespire.contract.event.IntegrationEvent.CloseReason;
import dev.codespire.contract.event.IntegrationEvent.ManualCommandReceived;
import dev.codespire.contract.event.IntegrationEvent.PrAction;
import dev.codespire.contract.event.IntegrationEvent.PullRequestClosed;
import dev.codespire.contract.event.IntegrationEvent.PullRequestEventReceived;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.port.RawWebhook;
import dev.codespire.contract.port.ScmIngress;
import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.scm.Author;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ThreadLocation;
import dev.codespire.contract.scm.ThreadRef;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * GitHub webhook ingress (SCM-MAPPING §7): {@code X-Hub-Signature-256} HMAC-SHA256 verification (constant-time
 * compare) and translation of the {@code pull_request} / {@code issue_comment} events into integration events.
 * The self-loop guard (dropping bot-authored events, ADR-013) runs downstream in
 * the orchestrator, which holds the registry's resolved bot account id; each
 * event carries its author (the numeric GitHub id as {@code providerUserId}, so
 * the guard can match it).
 *
 * <p>Takes the per-repo webhook secret directly, not a {@link GitHubConfig}: the
 * ingress needs no API token or base URL — the internet-facing gateway holds
 * neither.
 */
public class GitHubIngress implements ScmIngress {

    private static final String HMAC_SHA256 = "HmacSHA256";

    // owner/repo slug charset — second layer behind the HMAC: must start and end
    // alphanumeric, so a path-traversal shape like ".." can never form a segment.
    private static final Pattern SLUG = Pattern.compile("[A-Za-z0-9](?:[A-Za-z0-9._-]*[A-Za-z0-9])?");

    // How GitHub writes an @-mention in a raw comment body. Lives here because only this ingress
    // knows the payload's rendering — the core is told WHO was mentioned, never how to read it.
    private static final Pattern MENTION = Pattern.compile("@([A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)");

    private final String webhookSecret;
    private final ObjectMapper mapper;
    private final Set<String> commands;
    private final boolean reviewDrafts;

    public GitHubIngress(String webhookSecret, ObjectMapper mapper, Set<String> commands) {
        this(webhookSecret, mapper, commands, false);
    }

    /**
     * @param reviewDrafts draft-PR policy (config {@code spire.review.draft-prs}): {@code false}
     *                     (default) skips draft opened/reopened/synchronize and instead reviews on
     *                     {@code ready_for_review}; {@code true} restores reviewing drafts immediately
     *                     (and then ignores {@code ready_for_review}, since the PR was already reviewed).
     */
    public GitHubIngress(String webhookSecret, ObjectMapper mapper, Set<String> commands, boolean reviewDrafts) {
        this.webhookSecret = webhookSecret;
        this.mapper = mapper;
        this.commands = Set.copyOf(commands);
        this.reviewDrafts = reviewDrafts;
    }

    @Override
    public ScmType type() {
        return ScmType.GITHUB;
    }

    @Override
    public boolean verifySignature(RawWebhook raw) {
        // Defense in depth: a blank configured secret must never verify — an empty HMAC
        // key is a known key an attacker could sign with.
        if (webhookSecret == null || webhookSecret.isBlank()) {
            return false;
        }
        String header = header(raw, "x-hub-signature-256");
        if (header == null || !header.startsWith("sha256=")) {
            return false;
        }
        byte[] expected;
        try {
            expected = HexFormat.of().parseHex(header.substring("sha256=".length()));
        } catch (IllegalArgumentException malformedHex) {
            return false;
        }
        try {
            Mac mac = Mac.getInstance(HMAC_SHA256);
            mac.init(new SecretKeySpec(webhookSecret.getBytes(StandardCharsets.UTF_8), HMAC_SHA256));
            byte[] actual = mac.doFinal(raw.body());
            return MessageDigest.isEqual(expected, actual); // constant-time
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", e);
        }
    }

    @Override
    public List<IntegrationEvent> translate(RawWebhook raw) {
        String event = header(raw, "x-github-event");
        if (event == null) {
            return List.of();
        }
        JsonNode payload = parse(raw.body());
        return switch (event) {
            case "pull_request" -> pullRequest(payload);
            case "issue_comment" -> issueComment(payload);
            case "pull_request_review_comment" -> reviewCommentReply(payload);
            case "check_suite", "check_run", "status" -> GitHubCheckEvents.translate(event, payload, repo(payload));
            default -> List.of(); // ping and everything else are no-ops
        };
    }

    @Override public List<IntegrationEvent> activity(RawWebhook raw) {
        JsonNode root=parse(raw.body());String event=header(raw,"x-github-event");
        if(event==null)return List.of();
        String actor=root.path("sender").path("id").asText(null),kind,branch=null,head=null,review=null,comment=null,mergedBy=null;
        long pr=0;boolean fix=false;
        if("push".equals(event)) {
            kind="push";branch=root.path("ref").asText("");head=root.path("after").asText(null);
        } else if("pull_request".equals(event) || "pull_request_review".equals(event)) {
            var pull=root.path("pull_request");pr=pull.path("number").asLong();
            branch="refs/heads/"+pull.path("head").path("ref").asText("");head=pull.path("head").path("sha").asText(null);
            if("pull_request_review".equals(event)) {
                if(!java.util.Set.of("submitted","dismissed").contains(root.path("action").asText()))return List.of();
                var nativeReview=root.path("review");review=nativeReview.path("id").asText(null);
                kind="commented".equalsIgnoreCase(nativeReview.path("state").asText())?"comment":"approval";
                if("comment".equals(kind))comment=review;
            } else {
                String action=root.path("action").asText();
                if(!java.util.Set.of("synchronize","edited","closed").contains(action))return List.of();
                // A close is a merge or an abandonment, not a push. The merger is merged_by, never the sender (M4 land, A2).
                boolean merged="closed".equals(action) && pull.path("merged").asBoolean(false);
                kind=!"closed".equals(action)?"push":merged?"merged":"closed";
                if(merged)mergedBy=pull.path("merged_by").path("id").asText(null);
            }
        } else if("issue_comment".equals(event) || "pull_request_review_comment".equals(event)) {
            if(!"created".equals(root.path("action").asText()))return List.of();
            if("issue_comment".equals(event) && !root.path("issue").has("pull_request"))return List.of();
            pr=("issue_comment".equals(event)?root.path("issue"):root.path("pull_request")).path("number").asLong();
            kind="comment";comment=root.path("comment").path("id").asText(null);
            String body=root.path("comment").path("body").asText("").strip();
            var parsed=parseCommand(body);fix=parsed!=null && "fix".equals(parsed.command());
        } else return List.of();
        return List.of(new IntegrationEvent.RepositoryActivity(repo(root),kind,actor,branch,head,pr,review,comment,fix,mergedBy));
    }

    /**
     * Draft-PR policy (config {@code spire.review.draft-prs}): with
     * {@link #reviewDrafts} false (default), a draft never triggers a review on
     * open/reopen/synchronize — it fires instead when the author flips the PR to
     * {@code ready_for_review}. With {@code reviewDrafts} true, drafts are reviewed
     * immediately (today's behavior) and {@code ready_for_review} is then a no-op,
     * since the PR was already reviewed on open. Closing always cancels regardless
     * of draft state.
     */
    private List<IntegrationEvent> pullRequest(JsonNode payload) {
        String action = payload.path("action").asText("");
        boolean draft = payload.path("pull_request").path("draft").asBoolean(false);
        boolean skipDraft = draft && !reviewDrafts;
        return switch (action) {
            case "opened", "reopened" -> skipDraft ? List.<IntegrationEvent>of() : prEvent(payload, PrAction.OPENED);
            case "synchronize" -> skipDraft ? List.<IntegrationEvent>of() : prEvent(payload, PrAction.UPDATED);
            case "ready_for_review" -> reviewDrafts ? List.<IntegrationEvent>of() : prEvent(payload, PrAction.OPENED);
            case "closed" -> List.of(new PullRequestClosed(repo(payload), prNumber(payload),
                    payload.path("pull_request").path("merged").asBoolean(false)
                            ? CloseReason.MERGED : CloseReason.DECLINED));
            default -> List.of();
        };
    }

    /**
     * Whether the source branch lives in a different repository than the base.
     *
     * <p>Compared by repository full name, which is what the payload gives. A MISSING head or base repo is null,
     * unknown provenance, which every reader treats as untrusted: GitHub omits the head repo when it has been
     * deleted, and nothing then shows the change came from the base repository. It used to read as not-a-fork, which
     * let a deleted fork's pull request reach reads only a same-repository change may make, such as its CI log and
     * code scanning alerts (review of PR #493, security H-2).
     */
    static Boolean fromFork(JsonNode pr) {
        String head = pr.path("head").path("repo").path("full_name").asText("");
        String base = pr.path("base").path("repo").path("full_name").asText("");
        if (head.isBlank() || base.isBlank()) {
            return null;
        }
        return !head.equals(base);
    }

    private List<IntegrationEvent> prEvent(JsonNode payload, PrAction action) {
        JsonNode pr = payload.path("pull_request");
        return List.of(new PullRequestEventReceived(
                repo(payload),
                prNumber(payload),
                action,
                pr.path("title").asText(""),
                pr.path("body").asText(""),
                pr.path("head").path("ref").asText(""),
                pr.path("base").path("ref").asText(""),
                (pr.path("head").path("sha").asText("")),
                author(pr.path("user")),
                pr.path("html_url").asText(""),
                type().providerType(),
                fromFork(pr)));
    }

    /**
     * A top-level PR comment. issue_comment fires for issues too; the {@code
     * issue.pull_request} node is present only on PRs. A "/command" body becomes
     * ManualCommandReceived when registered (the saga maps "review" -> force
     * review); an unregistered "/word" is not a command, so it falls through and
     * engages the bot normally, same as any other body: {@code AuthorReplied(topLevel
     * = true)}, answered in the review's summary comment as its conversation
     * "thread" (CONTRACT §4).
     */
    private List<IntegrationEvent> issueComment(JsonNode payload) {
        if (!"created".equals(payload.path("action").asText(""))
                || payload.path("issue").path("pull_request").isMissingNode()) {
            return List.of();
        }
        JsonNode comment = payload.path("comment");
        String text = comment.path("body").asText("").trim();
        RepoRef repo = repo(payload);
        long issueNumber = issueNumber(payload);
        ParsedCommand parsed = parseCommand(text);
        if (parsed != null) {
            return List.of(new ManualCommandReceived(repo, issueNumber, parsed.command(), parsed.args(),
                    author(comment.path("user")), null, null, comment.path("id").asText()));
        }
        String commentId = comment.path("id").asText();
        return List.of(new AuthorReplied(repo, issueNumber, ReviewIds.reviewId(repo, issueNumber),
                new ThreadRef(commentId), commentId, text, author(comment.path("user")), true,
                mentions(text)));
    }

    /**
     * A reply on a review (inline) comment thread (SCM-MAPPING §6). Emits AuthorReplied keyed to the
     * thread ROOT so the orchestrator can match it to a posted finding; the bot-self drop runs
     * downstream (ADR-013). Only handles the review-comment API surface — a plain top-level PR
     * (issue) comment fires the separate {@code issue_comment} webhook, handled in {@link
     * #issueComment} (its id doesn't address these review-comment endpoints).
     */
    private List<IntegrationEvent> reviewCommentReply(JsonNode payload) {
        if (!"created".equals(payload.path("action").asText(""))) {
            return List.of();
        }
        JsonNode comment = payload.path("comment");
        RepoRef repo = repo(payload);
        long prId = prNumber(payload);
        JsonNode replyTo = comment.path("in_reply_to_id");
        String threadRoot = replyTo.isMissingNode() || replyTo.isNull()
                ? comment.path("id").asText()
                : replyTo.asText();
        String body = comment.path("body").asText("").trim();
        ParsedCommand parsed = parseCommand(body);
        if (parsed != null) {
            return List.of(new ManualCommandReceived(repo, prId, parsed.command(), parsed.args(),
                    author(comment.path("user")), new ThreadRef(threadRoot), location(comment),
                    comment.path("id").asText()));
        }
        return List.of(new AuthorReplied(
                repo, prId, ReviewIds.reviewId(repo, prId),
                new ThreadRef(threadRoot), comment.path("id").asText(),
                body, author(comment.path("user")), false, mentions(body), location(comment)));
    }

    /**
     * The command a comment carries, or null when it is not one. A body that starts with "/" but
     * whose first word is not a recognised command is NOT a command — it is a comment that happens
     * to begin with a slash (a path, a fraction), and it goes on to engage the bot normally.
     */
    private ParsedCommand parseCommand(String text) {
        if (!text.startsWith("/")) {
            return null;
        }
        String[] parts = text.substring(1).split("\\s+", 2);
        String command = parts[0].toLowerCase(Locale.ROOT);
        return commands.contains(command)
                ? new ParsedCommand(command, parts.length > 1 ? parts[1] : "")
                : null;
    }

    private record ParsedCommand(String command, String args) {
    }

    /**
     * A review comment's diff position. {@code line} is the current NEW-side line; GitHub sends
     * {@code original_line} instead once the comment has gone outdated (the diff moved under it), so
     * fall back to that rather than reporting no location at all. {@code path} is always present on
     * this webhook.
     *
     * <p>{@code original_line} is in the ORIGINAL commit's numbering, not the current diff's — it is
     * usable here only because thread matching tolerates that drift. But this location is also the
     * fallback anchor {@code ConversationFindings#resolve} files a {@code /finding} at when the event
     * itself carries no location, so on an outdated thread it can now determine a tracked finding's
     * stored {@code path:line}, not just which thread a comment belongs to.
     */
    private static ThreadLocation location(JsonNode comment) {
        return ThreadLocation.of(comment.path("path").asText(null),
                firstInt(comment, "line", "original_line"));
    }

    /**
     * The first of {@code fields} present as an integer, else null.
     *
     * <p>Written as a loop rather than nested ternaries on purpose: {@code cond ? node.asInt() : (cond
     * ? node.asInt() : null)} mixes {@code int} and {@code Integer}, so binary numeric promotion
     * unboxes the null branch and it throws. A file-level GitHub comment (path set, {@code line} null)
     * is exactly that case.
     */
    private static Integer firstInt(JsonNode node, String... fields) {
        for (String field : fields) {
            if (node.path(field).isIntegralNumber()) {
                return node.path(field).asInt();
            }
        }
        return null;
    }

    /**
     * GitHub renders a mention as {@code @login} in the raw body. Logins are alphanumeric with
     * inner hyphens, so the pattern will not swallow trailing punctuation, and {@code @spire-bot}
     * yields "spire-bot" rather than matching a longer name that merely starts with it.
     */
    private static List<String> mentions(String text) {
        if (text == null || text.indexOf('@') < 0) {
            return List.of();
        }
        List<String> found = new ArrayList<>();
        Matcher m = MENTION.matcher(text);
        while (m.find()) {
            found.add(m.group(1));
        }
        return found;
    }

    private RepoRef repo(JsonNode payload) {
        String fullName = payload.path("repository").path("full_name").asText("");
        int slash = fullName.indexOf('/');
        if (slash <= 0) {
            throw new IllegalArgumentException("Webhook payload has no repository.full_name");
        }
        String owner = fullName.substring(0, slash);
        String repo = fullName.substring(slash + 1);
        if (!SLUG.matcher(owner).matches() || !SLUG.matcher(repo).matches()) {
            throw new IllegalArgumentException("Webhook repository.full_name has an invalid charset");
        }
        return new RepoRef(owner, repo);
    }

    private static long prNumber(JsonNode payload) {
        return payload.path("pull_request").path("number").asLong();
    }

    private static long issueNumber(JsonNode payload) {
        return payload.path("issue").path("number").asLong();
    }

    /** GitHub user object: numeric {@code id} is the stable identity the self-loop guard matches. */
    private Author author(JsonNode user) {
        return Author.of(
                user.path("id").asText(""),
                user.path("login").asText(""),
                user.path("login").asText(""));
    }

    private JsonNode parse(byte[] body) {
        try {
            return mapper.readTree(body);
        } catch (IOException e) {
            throw new UncheckedIOException("Unparseable webhook payload", e);
        }
    }

    private static String header(RawWebhook raw, String name) {
        for (Map.Entry<String, String> e : raw.headers().entrySet()) {
            if (e.getKey().equalsIgnoreCase(name)) {
                return e.getValue();
            }
        }
        return null;
    }
}
