package dev.codespire.contract.review;

import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.scm.RepoRef;

import java.util.List;
import java.util.Set;

/**
 * What the context aggregator asks every provider to resolve.
 *
 * <p>{@code references} is one neutral, recall-favouring set of candidates found in the PR's own
 * text — issue keys, page links, whatever a registered
 * {@link dev.codespire.contract.port.ContextReferenceSource} recognises. Each provider narrows it to
 * the entries it can actually resolve, so nothing outside a provider needs to know which syntax
 * belongs to which source.
 *
 * <p>{@code scmType} is the platform this review runs on. Some references are repo-relative — an
 * issue number means nothing without a repository AND a host, and the same {@code workspace/slug}
 * routinely exists on two platforms. A provider compares this against its own axis before resolving
 * such a reference against {@code repo}; core only carries the value. Null means the platform could
 * not be determined, in which case a provider needing it must decline.
 *
 * <p>{@code repoRules} is the repository's own {@code .codespire} file, already fetched. It arrives
 * as text rather than as something a provider retrieves because retrieval needs an SCM credential and
 * this aggregator is deliberately never given one — the same reason reference extraction runs at
 * diff-fetch. Null when the repository has no rules file.
 *
 * <p>{@code codeReferences} is the diff's own changed paths and identifiers (see
 * {@link CodeReferences}), carried separately from {@code references} rather than folded into it: a
 * code context provider works from a different vocabulary (file paths and symbols, not issue keys or
 * page links) and at a different volume, and {@code references} is deliberately recall-favouring in a
 * way that would flood a code-context provider fed tens to hundreds of identifiers per diff.
 *
 * <p>{@code ruleFiles} is {@code .codespire} plus the selected {@code .codespire.d/} files, already read from the
 * target branch (review quality increment 4a). Empty for a request built before it existed; then
 * {@link RuleFile#orLegacy} reads {@code repoRules}.
 *
 * <p>{@code ciContext} is the head commit's CI checks, failed-check log tails, code scanning alerts and the notes on
 * inputs not read, as context items, read at diff-fetch for the same reason as the rules (review quality increment
 * 6a). Empty for a request built before it existed.
 */
public record ContextRequest(String reviewId,
                             RepoRef repo,
                             long prId,
                             String commit,
                             Set<String> references,
                             Set<String> expectedSources,
                             ScmType scmType,
                             String repoRules,
                             CodeReferences codeReferences,
                             List<RuleFile> ruleFiles,
                             List<ContextItem> ciContext) {

    public ContextRequest {
        references = references == null ? null : Set.copyOf(references);
        expectedSources = expectedSources == null ? null : Set.copyOf(expectedSources);
        codeReferences = codeReferences == null ? CodeReferences.empty() : codeReferences;
        ruleFiles = ruleFiles == null ? List.of() : List.copyOf(ruleFiles);
        ciContext = ciContext == null ? List.of() : List.copyOf(ciContext);
    }

    // Without CI context — every construction site before increment 6a and any replayed record.
    public ContextRequest(String reviewId,
                          RepoRef repo,
                          long prId,
                          String commit,
                          Set<String> references,
                          Set<String> expectedSources,
                          ScmType scmType,
                          String repoRules,
                          CodeReferences codeReferences,
                          List<RuleFile> ruleFiles) {
        this(reviewId, repo, prId, commit, references, expectedSources, scmType, repoRules, codeReferences,
                ruleFiles, List.of());
    }

    /** This request with the given CI context; every other component is carried over. */
    public ContextRequest withCiContext(List<ContextItem> items) {
        return new ContextRequest(reviewId, repo, prId, commit, references, expectedSources, scmType, repoRules,
                codeReferences, ruleFiles, items);
    }

    // Without rule files — every construction site before increment 4a and any replayed record.
    public ContextRequest(String reviewId,
                          RepoRef repo,
                          long prId,
                          String commit,
                          Set<String> references,
                          Set<String> expectedSources,
                          ScmType scmType,
                          String repoRules,
                          CodeReferences codeReferences) {
        this(reviewId, repo, prId, commit, references, expectedSources, scmType, repoRules, codeReferences,
                List.of());
    }

    /** This request with the given rule files; every other component is carried over. */
    public ContextRequest withRuleFiles(List<RuleFile> files) {
        return new ContextRequest(reviewId, repo, prId, commit, references, expectedSources, scmType, repoRules,
                codeReferences, files, ciContext);
    }

    /** The rule files, or {@code repoRules} as {@code .codespire} for a request written before they existed. */
    public List<RuleFile> rules() {
        return RuleFile.orLegacy(ruleFiles, repoRules);
    }

    // Without code references — every existing construction site and any replayed record.
    public ContextRequest(String reviewId,
                          RepoRef repo,
                          long prId,
                          String commit,
                          Set<String> references,
                          Set<String> expectedSources,
                          ScmType scmType,
                          String repoRules) {
        this(reviewId, repo, prId, commit, references, expectedSources, scmType, repoRules,
                CodeReferences.empty());
    }
}
