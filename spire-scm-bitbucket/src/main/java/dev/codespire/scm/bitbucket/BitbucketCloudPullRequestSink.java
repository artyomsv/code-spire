package dev.codespire.scm.bitbucket;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.port.PullRequestCloser;
import dev.codespire.contract.port.PullRequestSink;
import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.contract.scm.RepoRef;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Opens a pull request on Bitbucket Cloud (SCM-MAPPING.md §8).
 *
 * <p><b>Bitbucket does not refuse a duplicate either</b>, so as on GitLab the find-first call is the
 * only thing between a redelivered record and two pull requests — not a second line of defence.
 *
 * <p><b>Its request body nests where the other two are flat.</b> A branch is
 * {@code source.branch.name}, not {@code head}; the number comes back as {@code id} and the link as
 * {@code links.html.href}. A missing nested node reads back through Jackson's {@code path(...)} as an
 * empty node rather than as an error, so a wrong nesting produces a zero and a blank URL rather than
 * a failure — which is why both are checked before a ref is built.
 *
 * <p><b>And it filters through a query LANGUAGE rather than through named parameters</b>, which is
 * the one place in these three adapters where a value is interpolated into a syntax instead of being
 * encoded as a parameter. See {@link #findByHead}.
 */
public class BitbucketCloudPullRequestSink implements PullRequestSink, PullRequestCloser {

    /**
     * Bitbucket's full wording, not its most generic sub-phrase.
     *
     * <p>This was {@code "no changes"} until a review pointed out that two generic words matched
     * against a 500-character raw body snippet will eventually match something else — and a false
     * match here reports a real failure as "the agent changed nothing", which is the one direction
     * the port exists to prevent. The full phrase plus the status is much harder to hit by accident.
     */
    private static final String NO_CHANGES = "there are no changes to be pulled";

    /** The status that wording must also carry; Bitbucket answers a validation refusal as 400. */
    private static final int BAD_REQUEST = 400;

    private final BitbucketCloudClient client;

    public BitbucketCloudPullRequestSink(BitbucketCloudClient client) {
        this.client = client;
    }

    @Override
    public ScmType type() {
        return ScmType.BITBUCKET_CLOUD;
    }

    @Override public boolean supportsDrafts() { return true; }

    @Override
    public PullRequestRef open(RepoRef repo, NewPullRequest request) {
        requireSupported(request);
        return PullRequestSink.requireObservedDraft(request, findByHead(repo, request.headBranch(), request.baseBranch())
                .orElseGet(() -> create(repo, request)));
    }

    private PullRequestRef create(RepoRef repo, NewPullRequest request) {
        String path = pullRequestsPath(repo);
        try {
            return read(client.postJson(path, Map.of(
                    "title", request.title(),
                    "draft", request.draft(),
                    "description", request.bodyMd(),
                    "source", Map.of("branch", Map.of("name", request.headBranch())),
                    "destination", Map.of("branch", Map.of("name", request.baseBranch())))),
                    "POST", path);
        } catch (BitbucketApiException e) {
            return recover(repo, request, e);
        }
    }

    /**
     * <b>The branch names go into a query LANGUAGE, so they are refused rather than escaped.</b>
     *
     * <p>A double quote is a legal character in a git refname — {@code git check-ref-format} does not
     * forbid it — and {@code URLEncoder} protects the transport, not Bitbucket's query parser: the
     * quote arrives decoded and terminates the string early. {@code x" OR state="OPEN} would widen
     * the clause to the repository's first open pull request, which the caller then records as this
     * run's delivery. That is not theoretical here: {@code /fix} reads the source branch from the
     * webhook projection, and a pull-request author controls it.
     *
     * <p>Refused rather than escaped because Bitbucket's own escaping rule for this language is not
     * something this repository has verified, and a wrong escape is indistinguishable from none.
     */
    @Override
    public Optional<Proposal> recoverProposal(RepoRef repo, NewPullRequest claim) {
        requireBranch(claim.headBranch(), "head");
        requireBranch(claim.baseBranch(), "base");
        String query = "source.branch.name=\"" + claim.headBranch() + "\" AND destination.branch.name=\""
                + claim.baseBranch() + "\"";
        String path = pullRequestsPath(repo) + "?state=OPEN&state=MERGED&state=DECLINED&state=SUPERSEDED&pagelen=50&q="
                + URLEncoder.encode(query, StandardCharsets.UTF_8);
        for (JsonNode row : client.getJson(path).path("values")) {
            String source = row.at("/source/repository/uuid").asText("");
            if (source.isBlank() || !source.equals(row.at("/destination/repository/uuid").textValue())) continue;
            if (!claim.identifies(row.path("description").asText(null))) continue;
            var match = proposal(read(row, "GET", path), row);
            if (match.isPresent()) return match;
        }
        return Optional.empty();
    }

    @Override
    public Map<Long, Proposal> readEndedProposals(RepoRef repo, List<Long> numbers) {
        if (numbers.isEmpty() || numbers.size() > MAX_PROPOSALS_PER_READ) return Map.of();
        String query = numbers.stream().map(n -> "id=" + n).collect(java.util.stream.Collectors.joining(" OR "));
        String path = pullRequestsPath(repo) + "?state=DECLINED&state=SUPERSEDED&state=MERGED&pagelen=50&q="
                + URLEncoder.encode(query, StandardCharsets.UTF_8);
        JsonNode rows = client.getJson(path).path("values");
        if (!rows.isArray() || rows.size() != numbers.size()) return Map.of();
        Map<Long, Proposal> results = new HashMap<>();
        for (JsonNode row : rows) {
            JsonNode id = row.path("id");
            if (!id.isIntegralNumber() || !id.canConvertToLong() || !numbers.contains(id.longValue())) return Map.of();
            PullRequestRef ref;
            try {
                ref = read(row, "GET", path);
            } catch (BitbucketApiException | IllegalArgumentException malformedIdentity) {
                return Map.of();
            }
            Proposal result = proposal(ref, row).orElse(null);
            if (result == null || result.state() == ProposalState.OPEN) return Map.of();
            if (results.put(ref.number(), result) != null) return Map.of();
        }
        return results;
    }

    @Override
    public Optional<Proposal> readProposal(RepoRef repo, long number) {
        String path = pullRequestsPath(repo) + "/" + number;
        JsonNode row = client.getJson(path);
        PullRequestRef ref = read(row, "GET", path);
        if (ref.number() != number) return Optional.empty();
        return proposal(ref, row);
    }

    private static Optional<Proposal> proposal(PullRequestRef ref, JsonNode row) {
        String state = row.path("state").asText();
        if ("OPEN".equals(state)) return Optional.of(Proposal.open(ref));
        if ("DECLINED".equals(state) || "SUPERSEDED".equals(state)) {
            if (row.hasNonNull("merge_commit")) return Optional.empty();
            return Optional.of(new Proposal(ref, ProposalState.CLOSED, null, null));
        }
        if (!"MERGED".equals(state)) return Optional.empty();
        return Optional.of(new Proposal(ref, ProposalState.MERGED, row.path("merge_commit").path("hash").asText(null),
                row.path("closed_by").path("uuid").asText(null)));
    }

    @Override
    public Optional<PullRequestRef> findByHead(RepoRef repo, String headBranch, String baseBranch) {
        requireBranch(headBranch, "source");
        requireBranch(baseBranch, "destination");
        // BOTH branches: a pull request is unique per (source, destination) pair, and Bitbucket will
        // hold two open from one source onto different destinations.
        String query = "source.branch.name=\"" + headBranch + "\""
                + " AND destination.branch.name=\"" + baseBranch + "\""
                + " AND state=\"OPEN\"";
        String path = pullRequestsPath(repo) + "?pagelen=1&q="
                + URLEncoder.encode(query, StandardCharsets.UTF_8);
        JsonNode found = client.getJson(path).path("values");
        if (!found.isArray() || found.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(read(found.get(0), "GET", path));
    }

    /** See the GitHub adapter for the full argument; only the nothing-to-propose wording is matched. */
    private PullRequestRef recover(RepoRef repo, NewPullRequest request, BitbucketApiException e) {
        String detail = e.getMessage() == null ? "" : e.getMessage().toLowerCase(Locale.ROOT);
        if (e.status() == BAD_REQUEST && detail.contains(NO_CHANGES)) {
            throw new NothingToPropose("the branch " + request.headBranch() + " has no changes "
                    + request.baseBranch() + " does not already have, so there is nothing to review", e);
        }
        try {
            return findByHead(repo, request.headBranch(), request.baseBranch()).orElseThrow(() -> e);
        } catch (BitbucketApiException lookupFailed) {
            if (lookupFailed != e) {
                e.addSuppressed(lookupFailed);
            }
            throw e;
        }
    }

    private static PullRequestRef read(JsonNode node, String method, String path) {
        long number = node.path("id").asLong(0);
        String url = node.path("links").path("html").path("href").asText("");
        if (number <= 0 || url.isBlank()) {
            throw new BitbucketApiException(200, method, path,
                    "response carried no pull request id or html link");
        }
        return new PullRequestRef(number, url, node.path("draft").isBoolean() ? node.path("draft").booleanValue() : null);
    }

    private static void requireBranch(String branch, String which) {
        if (branch == null || branch.isBlank()) {
            throw new IllegalArgumentException(
                    "a " + which + " branch is needed to look for its pull request");
        }
        if (branch.indexOf('"') >= 0 || branch.indexOf('\\') >= 0) {
            throw new IllegalArgumentException("a branch name carrying a quote or a backslash cannot "
                    + "be placed in Bitbucket's query language safely: " + branch);
        }
    }

    private static String pullRequestsPath(RepoRef repo) {
        return "/repositories/" + repo.workspace() + "/" + repo.slug() + "/pullrequests";
    }

    @Override
    public State inspect(Target target) {
        String path = pullRequestsPath(target.repository()) + "/" + target.number();
        JsonNode pr = client.getIdentityJson(path);
        if (!pr.path("id").isIntegralNumber() || !pr.path("id").canConvertToLong())
            throw new IllegalStateException("Invalid pull request number");
        PullRequestRef actual = read(pr, "GET", path);
        if (actual.number() != target.number() || !actual.url().equals(target.url()))
            throw new IllegalStateException("Unexpected pull request");
        String repo = target.repository().full();
        if (!repo.equalsIgnoreCase(pr.at("/source/repository/full_name").asText(""))
                || !repo.equalsIgnoreCase(pr.at("/destination/repository/full_name").asText(""))
                || !target.author().equals(pr.at("/author/account_id").asText(""))
                || !target.branch().equals(pr.at("/source/branch/name").textValue())
                || !target.base().equals(pr.at("/destination/branch/name").textValue())
                || !target.head().equals(pr.at("/source/commit/hash").textValue()))
            throw new IllegalStateException("Pull request identity changed");
        if ("MERGED".equals(pr.path("state").textValue())) return State.MERGED;
        if (!pr.path("merge_commit").isNull()) throw new IllegalStateException("Merge state unknown");
        return switch (pr.path("state").asText("")) {
            case "OPEN" -> State.OPEN;
            case "DECLINED" -> State.CLOSED;
            default -> throw new IllegalStateException("Unknown pull request state");
        };
    }

    @Override
    public void close(Target target) {
        if (inspect(target) != State.OPEN) throw new IllegalStateException("Pull request is not open");
        client.postJson(pullRequestsPath(target.repository()) + "/" + target.number() + "/decline", Map.of());
    }
}
