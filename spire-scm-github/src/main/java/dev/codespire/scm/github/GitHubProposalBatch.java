package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.port.PullRequestSink;
import dev.codespire.contract.port.PullRequestSink.Proposal;
import dev.codespire.contract.port.PullRequestSink.ProposalState;
import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.contract.scm.RepoRef;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class GitHubProposalBatch {
    private GitHubProposalBatch() {}

    static Map<Long, Proposal> read(GitHubClient client, RepoRef repo, List<Long> numbers) {
        if (numbers.isEmpty() || numbers.size() > PullRequestSink.MAX_PROPOSALS_PER_READ) return Map.of();
        var query = new StringBuilder("query($owner:String!,$name:String!){repository(owner:$owner,name:$name){");
        for (long number : numbers) {
            query.append("p").append(number).append(":pullRequest(number:").append(number)
                    .append("){number url state merged} ");
        }
        JsonNode rows = client.postGraphQl(query.append("}}").toString(),
                Map.of("owner", repo.workspace(), "name", repo.slug())).path("repository");
        if (!rows.isObject() || rows.size() != numbers.size()) return Map.of();
        Map<Long, Proposal> results = new HashMap<>();
        for (long number : numbers) {
            JsonNode row = rows.path("p" + number);
            JsonNode id = row.path("number");
            String url = row.path("url").textValue();
            if (!id.isIntegralNumber() || !id.canConvertToLong() || id.longValue() != number
                    || url == null || url.isBlank() || !row.path("merged").isBoolean()) return Map.of();
            boolean merged = row.path("merged").booleanValue();
            ProposalState state = merged ? ProposalState.MERGED : ProposalState.CLOSED;
            if (!state.name().equals(row.path("state").textValue())) return Map.of();
            PullRequestRef ref;
            try {
                ref = new PullRequestRef(number, url);
            } catch (IllegalArgumentException malformedIdentity) {
                return Map.of();
            }
            var proposal = new Proposal(ref, state, null, null);
            if (results.put(number, proposal) != null) return Map.of();
        }
        return results;
    }
}
