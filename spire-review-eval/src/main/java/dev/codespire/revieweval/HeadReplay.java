package dev.codespire.revieweval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.scm.Author;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.revieweval.HeadSelection.EvalHead;
import dev.codespire.worker.pipeline.ApiReplayPipeline;
import dev.codespire.worker.pipeline.ReplayContext;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Replays the selected heads one by one: the head's diff and context from git, the product's review through
 * {@link ApiReplayPipeline}, then its file. A head that fails records nothing and stays pending for the next run; the
 * spend cap stops the run before the call it would refuse.
 */
final class HeadReplay {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** What a head is replayed with. */
    record Tools(GitRepo git, ApiReplayPipeline pipeline, MeteredCalls meter) {
    }

    /** Where files go, the repository the pull requests belong to, and the settings each file repeats. */
    record Target(Path runsDir, RepoRef repo, ReplayOutput.Run run) {
    }

    private final Tools tools;
    private final Target target;
    private final Map<Long, PullRequest> pullRequests = new HashMap<>();

    HeadReplay(Tools tools, Target target) {
        this.tools = tools;
        this.target = target;
    }

    /** Every head in order, into the summary, until the spend cap stops the run. */
    void all(List<EvalHead> heads, RunSummary summary) {
        tools.git().fetch(commitsOf(heads));
        for (EvalHead head : heads) {
            try {
                summary.add(one(head));
            } catch (SpendCap.Reached e) {
                summary.add(new RunSummary.Row(name(head), "not finished: spend cap", tools.meter().drain(), null));
                summary.stop("the spend cap, because " + e.getMessage());
                return;
            }
        }
    }

    private RunSummary.Row one(EvalHead head) {
        ReviewResult result;
        try {
            result = reviewed(head);
        } catch (SpendCap.Reached e) {
            throw e;
        } catch (RuntimeException e) {
            System.err.println("REPLAY-FAILED " + name(head) + ": " + e.getClass().getSimpleName() + ": "
                    + e.getMessage());
            return new RunSummary.Row(name(head), "failed: " + e.getClass().getSimpleName(), tools.meter().drain(),
                    null);
        }
        List<MeteredCalls.CallRecord> calls = tools.meter().drain();
        if (result.degraded() && ReplayOutput.findings(result).isEmpty()) {
            // FindingsParser could not read the answer: not a completed review, so the head stays pending.
            return new RunSummary.Row(name(head), "failed: the answer could not be read", calls, null);
        }
        write(head, ReplayOutput.json(result, target.run(), calls));
        int findings = ReplayOutput.findings(result).size();
        System.out.println(name(head) + ": " + findings + " findings, "
                + Money.usdOrUnknown(ReplayOutput.totalCost(calls)));
        return new RunSummary.Row(name(head), "written", calls, findings);
    }

    private ReviewResult reviewed(EvalHead head) {
        PullRequest pr = pullRequest(head);
        GitDiffSource source = new GitDiffSource(tools.git(), new GitDiffSource.Basis(pr, head.base(),
                target.run().options().paths().agentsDir()));
        Diff diff = source.fetchDiff(pr.repo(), pr.prId(), head.head());
        return tools.pipeline().review(new ApiReplayPipeline.Head(pr, diff, ReplayContext.of(source, pr, diff)));
    }

    /** The pull request at this head: its title and body from {@code <pr>.json}, which the workflow reads with gh. */
    private PullRequest pullRequest(EvalHead head) {
        PullRequest text = pullRequests.computeIfAbsent(head.pr(), this::readText);
        return new PullRequest(target.repo(), head.pr(), text.title(), text.description(), "", head.baseRefName(),
                head.head(), Author.of("", "", ""), "");
    }

    private PullRequest readText(long pr) {
        Path file = target.run().options().paths().pullRequestDir().resolve(pr + ".json");
        try {
            JsonNode root = MAPPER.readTree(Files.readString(file));
            return new PullRequest(target.repo(), pr, root.path("title").asText(""), root.path("body").asText(""),
                    "", "", "", null, "");
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read the title and body of #" + pr + " from " + file, e);
        }
    }

    private void write(EvalHead head, String json) {
        try {
            Files.createDirectories(target.runsDir());
            Files.writeString(target.runsDir().resolve(head.outputName()), json);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not write " + head.outputName(), e);
        }
    }

    /** Each base and head to replay, fetched once: a merged pull request's heads need not be on any branch. */
    static List<String> commitsOf(List<EvalHead> heads) {
        Set<String> commits = new LinkedHashSet<>();
        for (EvalHead head : heads) {
            commits.add(head.base());
            commits.add(head.head());
        }
        return List.copyOf(commits);
    }

    private static String name(EvalHead head) {
        return "#" + head.pr() + " " + head.head().substring(0, HeadSelection.SHORT_SHA);
    }
}
