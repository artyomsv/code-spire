package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.scm.OpenReviewThread;
import dev.codespire.contract.scm.RepoRef;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The unresolved review threads of a pull request (land, artyomsv/code-spire#655), over GraphQL: REST does not say
 * whether a thread is resolved. An answer that lacks what this needs, or more pages than it reads, throws: a caller that
 * decides about a merge must not take a part of the list for the whole.
 */
final class GitHubOpenThreads {

    static final int PAGES = 20;

    private static final String QUERY = """
            query($owner:String!,$name:String!,$pr:Int!,$cursor:String){
              repository(owner:$owner,name:$name){ pullRequest(number:$pr){
                reviewThreads(first:100,after:$cursor){
                  pageInfo{hasNextPage endCursor}
                  nodes{isResolved path line
                    opened:comments(first:1){nodes{databaseId url author{...by}}}
                    recent:comments(last:10){nodes{body author{...by}}}}}}}}
            fragment by on Actor{... on User{databaseId} ... on Bot{databaseId}}""";

    private GitHubOpenThreads() {
    }

    static List<OpenReviewThread> read(GitHubClient client, RepoRef repo, long pullRequest) {
        List<OpenReviewThread> open = new ArrayList<>();
        String cursor = null;
        for (int page = 0; page < PAGES; page++) {
            JsonNode threads = client.postGraphQl(QUERY, variables(repo, pullRequest, cursor))
                    .path("repository").path("pullRequest").path("reviewThreads");
            if (!threads.path("nodes").isArray()) throw new IllegalStateException("GitHub listed no review threads");
            for (JsonNode node : threads.path("nodes")) {
                if (!node.path("isResolved").isBoolean()) {
                    throw new IllegalStateException("GitHub did not say whether a review thread is resolved");
                }
                if (!node.path("isResolved").asBoolean()) open.add(thread(node));
            }
            JsonNode next = threads.path("pageInfo").path("hasNextPage");
            if (!next.isBoolean()) throw new IllegalStateException("GitHub did not say whether more review threads follow");
            if (!next.asBoolean()) return List.copyOf(open);
            cursor = threads.path("pageInfo").path("endCursor").asText(null);
        }
        throw new IllegalStateException("The pull request has more review threads than " + PAGES + " pages");
    }

    private static OpenReviewThread thread(JsonNode node) {
        JsonNode first = node.path("opened").path("nodes").path(0);
        List<OpenReviewThread.Comment> recent = new ArrayList<>();
        for (JsonNode comment : node.path("recent").path("nodes")) {
            recent.add(new OpenReviewThread.Comment(author(comment), comment.path("body").asText("")));
        }
        return new OpenReviewThread(first.path("databaseId").asText(""), first.path("url").asText(null),
                node.path("path").asText(null), node.path("line").isIntegralNumber() ? node.path("line").asInt() : null,
                author(first), recent);
    }

    /** The author's numeric id; blank for a deleted account and for a kind of actor that has none. */
    private static String author(JsonNode comment) {
        JsonNode id = comment.path("author").path("databaseId");
        return id.isIntegralNumber() ? id.asText() : "";
    }

    private static Map<String, Object> variables(RepoRef repo, long pullRequest, String cursor) {
        Map<String, Object> variables = new HashMap<>(); // a null cursor is sent, which Map.of refuses
        variables.put("owner", repo.workspace());
        variables.put("name", repo.slug());
        variables.put("pr", (int) pullRequest);
        variables.put("cursor", cursor);
        return variables;
    }
}
