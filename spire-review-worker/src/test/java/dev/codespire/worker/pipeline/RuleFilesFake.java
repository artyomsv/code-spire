package dev.codespire.worker.pipeline;

import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.review.RuleFile;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.contract.scm.RepoRef;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A forge holding one branch's files for {@link RepoRuleFiles} tests: it records every branch and path read, and a file
 * whose text is {@code FAIL-READ}, or a {@code FAIL-LISTING} key, makes the read or the listing throw.
 */
final class RuleFilesFake {

    static final RepoRef REPO = new RepoRef("TEST-WS", "TEST-REPO");

    final Map<String, String> files = new LinkedHashMap<>();
    final List<String> branchesRead = new ArrayList<>();
    final List<String> branchesReadPaths = new ArrayList<>();

    /** The rule files a review on the target branch {@code TEST-main} gets for these changed paths. */
    List<RuleFile> read(List<String> changed, boolean truncated) {
        return RepoRuleFiles.read(source(), REPO, "TEST-main", changed, truncated);
    }

    static List<String> names(List<RuleFile> rules) {
        return rules.stream().map(RuleFile::name).toList();
    }

    DiffSource source() {
        return new DiffSource() {
            @Override public ScmType type() { return ScmType.GITHUB; }
            @Override public String apiHost() { return "api.example.invalid"; }
            @Override public PullRequest fetchPullRequest(RepoRef repo, long prId) { return null; }
            @Override public Diff fetchDiff(RepoRef repo, long prId, String commit) { return null; }

            @Override
            public String fetchTextFileOnBranch(RepoRef repo, String branch, String path) {
                branchesRead.add(branch);
                branchesReadPaths.add(path);
                if ("FAIL-READ".equals(files.get(path))) {
                    throw new IllegalStateException("TEST response body with a TEST-token");
                }
                return files.get(path);
            }

            @Override
            public List<String> listFilesOnBranch(RepoRef repo, String branch, String folder) {
                branchesRead.add(branch);
                if (files.containsKey("FAIL-LISTING")) {
                    throw new IllegalStateException("TEST listing failure");
                }
                return files.keySet().stream().filter(name -> name.startsWith(folder + "/")).toList();
            }
        };
    }
}
