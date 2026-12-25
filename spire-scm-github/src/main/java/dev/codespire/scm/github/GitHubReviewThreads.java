package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.port.ReviewThreads;
import dev.codespire.contract.scm.OpenReviewThread;
import dev.codespire.contract.scm.RepoRef;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The review threads of one pull request (land, artyomsv/code-spire#655). They are read and resolved over GraphQL,
 * because REST does not say whether a thread is resolved, and by the thread's own node id, so a resolve does not walk
 * the pull request again. An answer that lacks what this needs, or more pages than it reads, throws: a caller that
 * decides about a merge must not take a part of the list for the whole.
 */
public final class GitHubReviewThreads implements ReviewThreads {

    static final int PAGES = 20;

    private static final String THREAD = """
            fragment thread on PullRequestReviewThread{id isResolved resolvedBy{databaseId} path line
              opened:comments(first:1){nodes{databaseId url author{...by}}}
              recent:comments(last:10){nodes{body author{...by}}}}
            fragment by on Actor{... on User{databaseId} ... on Bot{databaseId}}""";
    private static final String ALL = """
            query($owner:String!,$name:String!,$pr:Int!,$cursor:String){
              repository(owner:$owner,name:$name){ pullRequest(number:$pr){
                reviewThreads(first:100,after:$cursor){pageInfo{hasNextPage endCursor} nodes{...thread}}}}}
            """ + THREAD;
    private static final String ONE = """
            query($id:ID!){node(id:$id){...thread}}
            """ + THREAD;
    private static final String RESOLVE = """
            mutation($id:ID!){resolveReviewThread(input:{threadId:$id}){thread{isResolved}}}""";

    private final GitHubClient client;
    private final RepoRef repo;
    private final long pullRequest;

    public GitHubReviewThreads(GitHubClient client, RepoRef repo, long pullRequest) {
        this.client = client;
        this.repo = repo;
        this.pullRequest = pullRequest;
    }

    @Override
    public Snapshot read() {
        List<OpenReviewThread> open = new ArrayList<>();
        Map<String, String> resolvedBy = new HashMap<>();
        String cursor = null;
        for (int page = 0; page < PAGES; page++) {
            JsonNode threads = client.postGraphQl(ALL, variables(cursor))
                    .path("repository").path("pullRequest").path("reviewThreads");
            if (!threads.path("nodes").isArray()) throw new IllegalStateException("GitHub listed no review threads");
            for (JsonNode node : threads.path("nodes")) {
                if (!resolved(node)) {
                    open.add(thread(node));
                } else if (node.path("resolvedBy").path("databaseId").isIntegralNumber()) {
                    resolvedBy.put(rootComment(node), node.path("resolvedBy").path("databaseId").asText());
                }
            }
            JsonNode next = threads.path("pageInfo").path("hasNextPage");
            if (!next.isBoolean()) throw new IllegalStateException("GitHub did not say whether more review threads follow");
            if (!next.asBoolean()) return new Snapshot(open, resolvedBy);
            cursor = threads.path("pageInfo").path("endCursor").asText(null);
        }
        throw new IllegalStateException("The pull request has more review threads than " + PAGES + " pages");
    }

    @Override
    public Optional<OpenReviewThread> again(OpenReviewThread thread) {
        JsonNode node = client.postGraphQl(ONE, Map.of("id", thread.id())).path("node");
        if (node.isNull()) return Optional.empty(); // deleted since it was listed
        return resolved(node) ? Optional.empty() : Optional.of(thread(node));
    }

    /**
     * On the thread or nowhere: the comment sink's reply falls back to a comment on the pull request when the thread is
     * gone, and a reason beside no thread explains nothing.
     */
    @Override
    public void reply(OpenReviewThread thread, String bodyMd) {
        client.postJson("/repos/" + repo.full() + "/pulls/" + pullRequest + "/comments/" + thread.ref() + "/replies",
                Map.of("body", bodyMd));
    }

    @Override
    public void resolve(OpenReviewThread thread) {
        JsonNode answered = client.postGraphQl(RESOLVE, Map.of("id", thread.id())).path("resolveReviewThread").path("thread");
        if (!answered.path("isResolved").asBoolean(false)) {
            throw new IllegalStateException("GitHub did not confirm that the review thread is resolved");
        }
    }

    private static boolean resolved(JsonNode node) {
        if (!node.path("isResolved").isBoolean()) {
            throw new IllegalStateException("GitHub did not say whether a review thread is resolved");
        }
        return node.path("isResolved").asBoolean();
    }

    private static OpenReviewThread thread(JsonNode node) {
        JsonNode first = node.path("opened").path("nodes").path(0);
        List<OpenReviewThread.Comment> recent = new ArrayList<>();
        for (JsonNode comment : node.path("recent").path("nodes")) {
            recent.add(new OpenReviewThread.Comment(author(comment), comment.path("body").asText("")));
        }
        return new OpenReviewThread(node.path("id").asText(""), rootComment(node), first.path("url").asText(null),
                node.path("path").asText(null), node.path("line").isIntegralNumber() ? node.path("line").asInt() : null,
                author(first), recent);
    }

    /** The first comment's id. GitHub sends ids above 32 bits here too, and the node keeps the number as it came. */
    private static String rootComment(JsonNode node) {
        return node.path("opened").path("nodes").path(0).path("databaseId").asText("");
    }

    /** The author's numeric id; blank for a deleted account and for a kind of actor that has none. */
    private static String author(JsonNode comment) {
        JsonNode id = comment.path("author").path("databaseId");
        return id.isIntegralNumber() ? id.asText() : "";
    }

    private Map<String, Object> variables(String cursor) {
        Map<String, Object> variables = new HashMap<>(); // a null cursor is sent, which Map.of refuses
        variables.put("owner", repo.workspace());
        variables.put("name", repo.slug());
        variables.put("pr", (int) pullRequest);
        variables.put("cursor", cursor);
        return variables;
    }
}
