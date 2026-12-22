package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.scm.CheckRun;
import dev.codespire.contract.scm.LogTail;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.work.WorkReviewChecks.Evidence;
import dev.codespire.orchestrator.work.WorkReviewChecks.Outcome;
import dev.codespire.secrets.SecretScrub;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The reasons the logs and annotations of the failed checks give, inside one time budget. The checks are the ones the
 * review gate counted, each with its own handles, so nothing here looks a check up by name or adds one the gate does not hold.
 */
final class WorkReviewCheckRead {
    static final int MAX_JOBS = 12;
    static final int MAX_SECTION = 18_000;
    /** What a finished run without a conclusion reads as: nothing says how it ended. */
    private static final String NO_CONCLUSION = "completed";

    /**
     * @param head the commit the checks ran on, whose CI files verify their names
     * @param failed the checks that hold the review, as the gate read them; it names at most
     *               {@link dev.codespire.contract.port.PullRequestLander#MAX_FAILED_CHECKS}, more than {@link #MAX_JOBS}
     * @param budget the time the whole read may take
     * @param logKib how much of the end of each log is read
     */
    record Ask(RepoRef repo, String head, List<FailedCheck> failed, SecretScrub scrub, Duration budget, int logKib) {}

    /** One log. {@code facts} is null when its end was not read; {@code size} is null when the check has no log. */
    private record Log(List<String> facts, CheckLogNotice.Size size) {}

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
        List<FailedCheck> failed = ask.failed().stream().sorted(Comparator.comparing(FailedCheck::name)).toList();
        boolean readable = !failed.isEmpty() && failed.size() <= MAX_JOBS && failed.stream().allMatch(WorkReviewCheckRead::readable);
        return readable ? targets(failed) : new Evidence(Outcome.INSUFFICIENT);
    }

    private static boolean readable(FailedCheck check) {
        return !check.name().isBlank() && !check.conclusion().isBlank() && !NO_CONCLUSION.equals(check.conclusion());
    }

    private Evidence targets(List<FailedCheck> failed) throws InterruptedException {
        Future<List<String>> files = reads.submit(() -> source.fetchCiDefinitions(ask.repo(), ask.head()));
        List<Future<Log>> logs = failed.stream().map(job -> reads.submit(() -> log(job))).toList();
        List<Future<List<String>>> annotated = failed.stream().map(job -> reads.submit(() -> places(job))).toList();
        List<String> definitions = await(files, deadline - ask.budget().toNanos() / 2); // slow files never cost the logs
        List<WorkReviewFixPrompt.Target> targets = new ArrayList<>();
        List<CheckLogNotice.Size> sizes = new ArrayList<>();
        boolean allRead = true;
        for (int i = 0; i < failed.size(); i++) {
            String name = CheckDiagnostics.jobName(ask.scrub(), failed.get(i).name(), definitions == null ? List.of() : definitions);
            Log log = await(logs.get(i), deadline);
            if (log != null && log.size() != null) sizes.add(log.size());
            List<String> facts = log == null ? null : log.facts();
            List<String> places = await(annotated.get(i), deadline);
            allRead &= facts != null && places != null;
            targets.add(new WorkReviewFixPrompt.Target(i + 1, "check:" + (i + 1), "BLOCKER", name,
                    CheckDiagnostics.message(facts == null ? List.of() : facts, places == null ? List.of() : places), null, true));
        }
        boolean actionable = targets.stream().anyMatch(target -> !CheckDiagnostics.UNAVAILABLE.equals(target.message()));
        CheckLogNotice notice = CheckLogNotice.of(ask.head(), ask.logKib(), sizes);
        if (!actionable) return new Evidence(allRead ? Outcome.UNLOCATED : Outcome.INSUFFICIENT, List.of(), notice);
        if (WorkReviewFixPrompt.checks(targets).length() > MAX_SECTION) return new Evidence(Outcome.INSUFFICIENT, List.of(), notice);
        return new Evidence(Outcome.READY, List.copyOf(targets), notice);
    }

    private Log log(FailedCheck job) {
        if (job.logRef() == null || job.logRef().isBlank()) return new Log(List.of(), null);
        int limit = ask.logKib() * 1024;
        LogTail tail = source.fetchCheckLogTail(ask.repo(), new CheckRun(job.name(), job.conclusion(), job.logRef()), limit);
        if (tail == null) return new Log(null, null);
        boolean oversized = !tail.reachedEnd() || tail.totalBytes() != null && tail.totalBytes() > limit;
        return new Log(CheckDiagnostics.readable(tail) ? CheckDiagnostics.logFacts(ask.scrub(), tail) : null,
                new CheckLogNotice.Size(tail.totalBytes(), oversized));
    }

    private List<String> places(FailedCheck job) {
        if (job.runRef() == null || job.runRef().isBlank()) return List.of();
        return CheckDiagnostics.places(ask.scrub(), source.fetchCheckAnnotations(ask.repo(), job.runRef()));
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
