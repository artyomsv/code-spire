package dev.codespire.revieweval;

import dev.codespire.contract.llm.LlmCredential;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.llmcatalog.CatalogDocument;
import dev.codespire.llmcatalog.CatalogException;
import dev.codespire.llmcatalog.CatalogModel;
import dev.codespire.llmcatalog.CatalogParser;
import dev.codespire.revieweval.HeadSelection.EvalHead;
import dev.codespire.worker.adapters.ReplayLlmClients;
import dev.codespire.worker.pipeline.ApiReplayPipeline;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;

/**
 * The API replay of the review evaluation (review agents 2c): every head of the evaluation set reviewed by the
 * product's API path at one depth, with one model, under a spend cap, into {@code tools/review-eval/runs/<tag>/}.
 * Run from the repository root by {@code .github/workflows/review-eval-api.yml}; every setting comes from the
 * environment ({@link EvalOptions}), the key from {@code REVIEW_EVAL_API_KEY}.
 *
 * <p>Exit 0: every selected head was written, or the spend cap stopped the run (the summary says so). Exit 1: a head
 * failed. Exit 2: a setting was refused before anything was spent.
 */
public final class ReviewEvalMain {

    static final Path RUNS_ROOT = Path.of("tools/review-eval/runs");
    static final Path CATALOG = Path.of("ai-catalog/v1/catalog.yaml");
    static final String API_KEY = EvalOptions.PREFIX + "API_KEY";

    private ReviewEvalMain() {
    }

    public static void main(String[] args) {
        int exit;
        try {
            exit = run(System.getenv());
        } catch (IllegalArgumentException e) {
            System.err.println("::error::" + e.getMessage());
            exit = 2;
        }
        System.exit(exit);
    }

    static int run(Map<String, String> env) {
        EvalOptions options = EvalOptions.from(env);
        System.out.println("API replay: " + options.describe());
        CatalogModel entry = ModelPrice.entryOf(catalog(), options.endpoint().model());
        ModelPrice price = ModelPrice.of(entry);
        Path runsDir = options.runsDir(RUNS_ROOT);
        String sentEffort = ReplayCredential.sentEffort(options, entry);
        TagEffort.refuseMixed(runsDir, sentEffort, ReplayCredential.catalogEffort(options, entry));
        List<EvalHead> heads = HeadSelection.select(HeadSelection.readAll(options.paths().setDir()), options.prs(),
                head -> Files.exists(runsDir.resolve(head.outputName())));
        if (heads.isEmpty()) {
            System.out.println("Nothing to replay: every selected head already has a file in " + runsDir);
            return 0;
        }
        SpendCap cap = new SpendCap(options.capMillicents());
        MeteredCalls meter = new MeteredCalls(cap, price);
        LlmCredential credential = ReplayCredential.of(options, entry, apiKey(env));
        ApiReplayPipeline pipeline = new ApiReplayPipeline(new ApiReplayPipeline.Setup(
                ReplayLlmClients.clientFor(credential), options.depth(), options.verify()), meter);
        HeadReplay replay = new HeadReplay(new HeadReplay.Tools(new GitRepo(Path.of(".")), pipeline, meter),
                new HeadReplay.Target(runsDir, repo(env), new ReplayOutput.Run(options, entry.modelId(), sentEffort)));
        RunSummary summary = new RunSummary(settingsLine(options, sentEffort));
        replay.all(heads, summary);
        publish(summary.markdown(cap), env);
        return summary.anyFailed() ? 1 : 0;
    }

    /** The job summary's settings, then the reasoning effort every call sent ("none" when it sent none). */
    static String settingsLine(EvalOptions options, String sentEffort) {
        return options.describe() + "; reasoning effort sent: " + (sentEffort == null ? "none" : sentEffort);
    }

    private static CatalogDocument catalog() {
        try {
            return CatalogParser.parse(Files.readString(CATALOG), CatalogParser.Mode.LENIENT);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read " + CATALOG, e);
        } catch (CatalogException e) {
            throw new IllegalArgumentException(CATALOG + " could not be read: " + e.getMessage(), e);
        }
    }

    /** The key, from the one variable the workflow sets from its secret; never printed. */
    private static String apiKey(Map<String, String> env) {
        String key = env.get(API_KEY);
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException(API_KEY + " is required: add the repository secret REVIEW_EVAL_API_KEY");
        }
        return key.strip();
    }

    /** The repository the pull requests belong to, from the workflow ({@code owner/name}). */
    static RepoRef repo(Map<String, String> env) {
        String full = env.getOrDefault("GITHUB_REPOSITORY", "artyomsv/code-spire");
        int slash = full.indexOf('/');
        if (slash <= 0 || slash == full.length() - 1) {
            throw new IllegalArgumentException("GITHUB_REPOSITORY must be owner/name, not " + full);
        }
        return new RepoRef(full.substring(0, slash), full.substring(slash + 1));
    }

    /** The table to the log, and to the job summary when the workflow gives one. */
    private static void publish(String markdown, Map<String, String> env) {
        System.out.println(markdown);
        String summaryFile = env.get("GITHUB_STEP_SUMMARY");
        if (summaryFile == null || summaryFile.isBlank()) {
            return;
        }
        try {
            Files.writeString(Path.of(summaryFile), markdown, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            System.err.println("Could not write the job summary: " + e.getMessage());
        }
    }
}
