package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.scm.CheckRun;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.work.WorkReviewChecks.Evidence;
import dev.codespire.orchestrator.work.WorkReviewChecks.Outcome;
import dev.codespire.secrets.SecretScrub;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** One read of a head's failed checks and the reasons their logs give, inside one time budget. */
final class WorkReviewCheckRead {
    static final int MAX_JOBS = 12;
    static final int MAX_SECTION = 18_000;
    private static final int MAX_INVENTORY = 1_000;
    /** The review gate's classification (GitHubCheckReduction): what is neither passing nor running holds the review. */
    private static final Set<String> PASSING = Set.of("success", "neutral", "skipped");
    private static final Set<String> RUNNING = Set.of("queued", "in_progress", "waiting", "requested", "pending");

    /**
     * @param red the names of the checks that hold the review: a failed check outside the repository's checks setting is
     *            not one of them
     * @param budget the time the whole read may take; the two lists get the first half
     */
    record Ask(RepoRef repo, String head, Set<String> red, SecretScrub scrub, Duration budget) {}

    private final DiffSource source;
    private final Ask ask;
    private final long deadline;
    private final ExecutorService reads = Executors.newVirtualThreadPerTaskExecutor();

    private WorkReviewCheckRead(DiffSource source, Ask ask) {
        this.source = source;
        this.ask = ask;
        this.deadline = System.nanoTime() + ask.budget().toNanos();
    }

    static Evidence read(DiffSource source, Ask ask) {
        WorkReviewCheckRead read = new WorkReviewCheckRead(source, ask);
        try {
            return read.evidence();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new Evidence(Outcome.INSUFFICIENT);
        } finally {
            // close() would wait past the deadline for an adapter ignoring interruption.
            read.reads.shutdownNow();
        }
    }

    private Evidence evidence() throws InterruptedException {
        List<CheckRun> checks = inventory();
        if (checks.isEmpty()) return new Evidence(Outcome.INSUFFICIENT);
        List<CheckRun> held = checks.stream().filter(check -> ask.red().contains(check.name())).toList();
        List<CheckRun> failed = held.stream().filter(WorkReviewCheckRead::failed).toList();
        if (failed.isEmpty())
            return new Evidence(held.stream().anyMatch(check -> RUNNING.contains(check.conclusion())) ? Outcome.PENDING : Outcome.SUPERSEDED);
        return failed.size() > MAX_JOBS ? new Evidence(Outcome.INSUFFICIENT) : targets(failed);
    }

    private static boolean failed(CheckRun check) {
        return !PASSING.contains(check.conclusion()) && !RUNNING.contains(check.conclusion());
    }

    /** The head's jobs by name, then its commit statuses by context; empty when either list could not be read. */
    private List<CheckRun> inventory() throws InterruptedException {
        // The two permissions are independent. A slow endpoint cannot prevent the other read from starting.
        long halfway = deadline - ask.budget().toNanos() / 2;
        Future<List<CheckRun>> runs = reads.submit(() -> source.fetchCheckRuns(ask.repo(), ask.head()));
        Future<List<CheckRun>> statuses = reads.submit(() -> source.fetchCommitStatuses(ask.repo(), ask.head()));
        List<CheckRun> jobs = await(runs, halfway);
        List<CheckRun> contexts = await(statuses, halfway);
        if (!readable(jobs) || !readable(contexts)) return List.of();
        List<CheckRun> all = new ArrayList<>(jobs.stream().sorted(Comparator.comparing(CheckRun::name)).toList());
        all.addAll(contexts.stream().sorted(Comparator.comparing(CheckRun::name)).toList());
        return all;
    }

    private static boolean readable(List<CheckRun> checks) {
        return checks != null && checks.size() <= MAX_INVENTORY && checks.stream().allMatch(check -> check != null
                && check.name() != null && !check.name().isBlank() && check.name().length() <= 512
                && check.conclusion() != null && !check.conclusion().isBlank());
    }

    private Evidence targets(List<CheckRun> failed) throws InterruptedException {
        List<Future<String>> messages = failed.stream().map(job -> reads.submit(() -> message(job))).toList();
        List<WorkReviewFixPrompt.Target> targets = new ArrayList<>();
        for (int i = 0; i < failed.size(); i++) {
            String name = CheckDiagnostics.clean(ask.scrub(), failed.get(i).name());
            if (name.isBlank() || name.length() > 160) return new Evidence(Outcome.INSUFFICIENT);
            String message = await(messages.get(i), deadline);
            targets.add(new WorkReviewFixPrompt.Target(i + 1, "check:" + (i + 1), "BLOCKER", name,
                    message == null ? CheckDiagnostics.UNAVAILABLE : message, null, true));
        }
        boolean actionable = targets.stream().anyMatch(target -> !CheckDiagnostics.UNAVAILABLE.equals(target.message()));
        if (!actionable || WorkReviewFixPrompt.checks(targets).length() > MAX_SECTION) return new Evidence(Outcome.INSUFFICIENT);
        return new Evidence(Outcome.READY, List.copyOf(targets));
    }

    private String message(CheckRun job) {
        if (job.logRef() == null || job.logRef().isBlank()) return CheckDiagnostics.UNAVAILABLE;
        return CheckDiagnostics.message(ask.scrub(), source.fetchCheckLogTail(ask.repo(), job, CheckDiagnostics.TAIL_BYTES));
    }

    /** The answer, or null when the read failed or its time ran out. */
    private static <T> T await(Future<T> read, long deadline) throws InterruptedException {
        try {
            return read.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (ExecutionException | TimeoutException unavailable) {
            read.cancel(true);
            return null;
        }
    }
}
