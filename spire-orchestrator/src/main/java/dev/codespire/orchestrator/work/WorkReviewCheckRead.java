package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.port.PullRequestLander.CheckScope;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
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

    record Ask(RepoRef repo, String head, List<FailedCheck> failed, SecretScrub scrub, Duration budget, int logKib, CheckScope scope) {}

    private final DiffSource source;
    private final Ask ask;
    private final long deadline;
    private final ExecutorService reads = Executors.newVirtualThreadPerTaskExecutor();
    /** Known as soon as a log is fetched, so a search that runs out of time does not lose it. */
    private final Queue<CheckLogNotice.Size> sizes = new ConcurrentLinkedQueue<>();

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
        boolean readable = !failed.isEmpty() && failed.size() < dev.codespire.contract.port.PullRequestLander.MAX_FAILED_CHECKS
                && failed.stream().allMatch(WorkReviewCheckRead::readable);
        return readable ? targets(failed) : new Evidence(Outcome.INSUFFICIENT);
    }

    private static boolean readable(FailedCheck check) {
        return !check.name().isBlank() && !check.conclusion().isBlank() && !"completed".equals(check.conclusion());
    }

    private record Identity(String log, String annotation) {
        boolean absent() { return log == null && annotation == null; }
    }

    private record Job(String name, Identity id, boolean dependency) {}
    private record Diagnostics(Future<List<String>> log, Future<List<String>> annotations) {}

    private final Map<String, Future<List<String>>> logs = new HashMap<>();
    private final Map<String, Future<List<String>>> annotations = new HashMap<>();
    private final Map<Identity, Diagnostics> jobs = new HashMap<>();
    private final Map<Identity, Future<List<Job>>> expansions = new HashMap<>();
    private final Set<String> truncated = ConcurrentHashMap.newKeySet();
    private int anonymous;
    private boolean overflow;
    private boolean complete = true;
    private boolean logsKnown = true;
    private Future<RelatedCheckFacts> checkout;

    private static String handle(String value) { return value == null || value.isBlank() ? null : value; }

    private static Identity identity(FailedCheck check) {
        return new Identity(handle(check.logRef()), handle(check.runRef()));
    }

    private Evidence targets(List<FailedCheck> failed) throws InterruptedException {
        // Reserve direct capacity before any discovery can schedule work. Handleless statuses share no identity.
        Set<Identity> direct = new HashSet<>();
        for (FailedCheck check : failed) {
            Identity id = identity(check);
            if (id.absent()) anonymous++;
            else direct.add(id);
        }
        if (direct.size() + anonymous > MAX_JOBS) return new Evidence(Outcome.INSUFFICIENT);
        Future<List<String>> files = submit(() -> source.fetchCiDefinitions(ask.repo(), ask.head()));
        for (FailedCheck check : failed) {
            Identity id = identity(check);
            if (!id.absent()) schedule(id, check.name(), check.conclusion());
        }
        if (ask.scope() == CheckScope.REQUIRED || ask.scope() == CheckScope.ALL && direct.size() > 1) startDiscovery(failed);
        List<String> definitions = await(files, deadline - ask.budget().toNanos() / 2);
        return render(failed, definitions);
    }

    private Evidence render(List<FailedCheck> failed, List<String> definitions) throws InterruptedException {
        List<WorkReviewFixPrompt.Target> targets = new ArrayList<>();
        for (FailedCheck check : failed) {
            Identity id = identity(check);
            String message = id.absent() ? CheckDiagnostics.UNAVAILABLE : message(diagnostics(id));
            if (CheckDiagnostics.UNAVAILABLE.equals(message) && expansions.containsKey(id)) {
                List<Job> found = await(expansions.get(id), deadline);
                if (found == null) discoveryFailed();
                else if (ask.scope() == CheckScope.REQUIRED) message = related(found, definitions);
                else if ("failure".equals(check.conclusion()) && covered(found)) continue;
            }
            int number = targets.size() + 1;
            targets.add(new WorkReviewFixPrompt.Target(number, "check:" + number, "BLOCKER",
                    name(check.name(), definitions), message, null, true));
        }
        return result(targets);
    }

    private void startDiscovery(List<FailedCheck> failed) {
        for (FailedCheck check : failed) {
            Identity id = identity(check);
            if (ask.scope() == CheckScope.ALL && (id.log() == null || id.annotation() == null
                    || !"failure".equals(check.conclusion()))) continue;
            if (!id.absent()) expansions.computeIfAbsent(id, key -> submit(() -> expand(check, diagnostics(key))));
        }
    }

    private String name(String name, List<String> definitions) {
        return CheckDiagnostics.jobName(ask.scrub(), name == null ? "" : name, definitions == null ? List.of() : definitions);
    }

    private <T> Future<T> submit(Callable<T> task) {
        return reads.submit(() -> {
            if (deadline - System.nanoTime() <= 0) return null;
            T answer = task.call();
            return deadline - System.nanoTime() > 0 ? answer : null;
        });
    }

    // Only registration is serialized. Provider calls and waits never hold the monitor.
    private synchronized Diagnostics diagnostics(Identity id) { return jobs.get(id); }

    private synchronized void schedule(Identity id, String name, String conclusion) {
        if (jobs.containsKey(id)) return;
        if (jobs.size() + anonymous >= MAX_JOBS) {
            overflow = true;
            return;
        }
        Future<List<String>> log = id.log() == null ? EMPTY : logs.computeIfAbsent(id.log(),
                ref -> submit(() -> logFacts(new CheckRun(name, conclusion, ref))));
        Future<List<String>> places = id.annotation() == null ? EMPTY : annotations.computeIfAbsent(id.annotation(),
                ref -> submit(() -> CheckDiagnostics.places(ask.scrub(), source.fetchCheckAnnotations(ask.repo(), ref))));
        jobs.put(id, new Diagnostics(log, places));
    }

    private static final Future<List<String>> EMPTY = CompletableFuture.completedFuture(List.of());

    /** Each direct job can start discovery as soon as both its handles answer, independently of slow peers. */
    private List<Job> expand(FailedCheck check, Diagnostics own) throws InterruptedException {
        if (!CheckDiagnostics.UNAVAILABLE.equals(message(own))) return List.of();
        if (ask.scope() == CheckScope.ALL && (truncated.contains(check.logRef())
                || await(own.log(), deadline) == null || await(own.annotations(), deadline) == null)) return List.of();
        if (deadline - System.nanoTime() <= 0) return null;
        DiffSource.RelatedFailures found = source.fetchRelatedFailures(ask.repo(), ask.head(), check);
        if (deadline - System.nanoTime() <= 0) return null;
        if (!found.complete()) discoveryFailed();
        if (ask.scope() == CheckScope.ALL) return causes(found);
        boolean dependencies = found.jobs().stream().anyMatch(DiffSource.RelatedJob::aggregated);
        Map<Identity, Job> unique = new LinkedHashMap<>();
        for (DiffSource.RelatedJob job : found.jobs()) {
            if (dependencies && !job.aggregated()) continue;
            Identity id = new Identity(handle(job.logRef()), handle(job.runRef()));
            if (id.absent()) {
                discoveryFailed();
                continue;
            }
            if (id.equals(identity(check))) continue;
            unique.putIfAbsent(id, new Job(job.name(), id, job.aggregated()));
            schedule(id, job.name(), "failure");
        }
        if (!unique.isEmpty()) verifyPaths();
        return List.copyOf(unique.values());
    }

    private synchronized void verifyPaths() {
        if (checkout == null) checkout = submit(() -> RelatedCheckFacts.from(source.fetchDiagnosticPaths(ask.repo(), ask.head())));
    }

    /** All-checks grouping can only reuse direct jobs. No sibling reads or recursive coverage. */
    private static List<Job> causes(DiffSource.RelatedFailures found) {
        if (!found.complete()) return List.of();
        return found.jobs().stream().filter(DiffSource.RelatedJob::aggregated)
                .map(job -> new Job(job.name(), new Identity(handle(job.logRef()), handle(job.runRef())), true)).toList();
    }

    private boolean covered(List<Job> causes) throws InterruptedException {
        if (causes == null || causes.isEmpty()) return false;
        for (Job cause : causes) {
            Identity id = cause.id();
            if (id.log() == null || id.annotation() == null
                    || ask.failed().stream().noneMatch(check -> "failure".equals(check.conclusion()) && identity(check).equals(id))
                    || CheckDiagnostics.UNAVAILABLE.equals(message(diagnostics(id)))) return false;
        }
        return true;
    }

    private synchronized void discoveryFailed() {
        if (ask.scope() == CheckScope.REQUIRED) logsKnown = false;
        incomplete();
    }

    private synchronized void incomplete() { complete = false; }

    private String message(Diagnostics read) throws InterruptedException {
        if (read == null) return CheckDiagnostics.UNAVAILABLE; // capacity exceeded
        List<String> facts = await(read.log(), deadline);
        List<String> places = await(read.annotations(), deadline);
        if (facts == null || places == null) incomplete();
        return CheckDiagnostics.message(facts == null ? List.of() : facts, places == null ? List.of() : places);
    }

    private String related(List<Job> related, List<String> definitions) throws InterruptedException {
        List<String> facts = new ArrayList<>();
        for (Job job : related) {
            String message = message(diagnostics(job.id()));
            if (CheckDiagnostics.UNAVAILABLE.equals(message)) continue;
            RelatedCheckFacts files = await(checkout, deadline);
            if (files == null) {
                incomplete();
                continue;
            }
            message = files.verified(message);
            if (!CheckDiagnostics.UNAVAILABLE.equals(message)) {
                String label = job.dependency() ? "Failed dependency: " : "Failed job in the same run: ";
                facts.add(label + name(job.name(), definitions) + "\n" + message);
            }
        }
        return facts.isEmpty() ? CheckDiagnostics.UNAVAILABLE : String.join("\n", facts);
    }

    static boolean fits(List<WorkReviewFixPrompt.Target> targets) {
        return WorkReviewFixPrompt.checks(targets).length() <= MAX_SECTION;
    }

    private synchronized Evidence result(List<WorkReviewFixPrompt.Target> targets) {
        CheckLogNotice notice = CheckLogNotice.of(ask.head(), ask.logKib(), List.copyOf(sizes));
        if (notice != null && notice.oversized() == 0 && (!logsKnown || overflow || notice.logs() != logs.size())) notice = null;
        if (overflow || !fits(targets))
            return new Evidence(Outcome.INSUFFICIENT, List.of(), notice);
        if (targets.stream().allMatch(target -> CheckDiagnostics.UNAVAILABLE.equals(target.message())))
            return new Evidence(complete ? Outcome.UNLOCATED : Outcome.INSUFFICIENT, List.of(), notice);
        return new Evidence(Outcome.READY, List.copyOf(targets), notice);
    }

    /** Empty when the check has no log or its log names no place; null when the log was not read to its end. */
    private List<String> logFacts(CheckRun job) {
        int limit = ask.logKib() * 1024;
        LogTail tail = source.fetchCheckLogTail(ask.repo(), job, limit);
        if (tail == null) return null;
        CheckLogNotice.Size size = CheckLogNotice.Size.of(tail, limit);
        sizes.add(size);
        if (size.oversized()) truncated.add(job.logRef());
        if (!CheckDiagnostics.readable(tail)) return null;
        String lines = size.oversized() ? CheckLogScan.fromFirstWholeLine(tail.text()) : tail.text();
        return CheckDiagnostics.logFacts(ask.scrub(), lines);
    }

    /** The answer, or null when the read failed or its time ran out. */
    private static <T> T await(Future<T> read, long deadline) throws InterruptedException {
        try {
            return read.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (CancellationException | ExecutionException | TimeoutException unavailable) {
            if (unavailable instanceof TimeoutException) read.cancel(true);
            return null;
        }
    }
}
