package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.scm.CheckRun;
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
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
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
    private final CheckLogReads tails;

    private WorkReviewCheckRead(DiffSource source, Ask ask) {
        this.source = source;
        this.ask = ask;
        this.tails = new CheckLogReads(source, ask);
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

    private final Map<String, Future<String>> logs = new HashMap<>();
    private final Map<String, Future<List<String>>> annotations = new HashMap<>();
    private final Set<Identity> jobs = new HashSet<>();
    private final View direct = new View();
    private final View related = new View();
    private final Map<Identity, Future<List<Job>>> expansions = new HashMap<>();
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
        Set<Identity> reserved = new HashSet<>();
        for (FailedCheck check : failed) {
            Identity id = identity(check);
            if (id.absent()) anonymous++;
            else reserved.add(id);
        }
        if (reserved.size() + anonymous > MAX_JOBS) return new Evidence(Outcome.INSUFFICIENT);
        Future<List<String>> files = submit(() -> source.fetchCiDefinitions(ask.repo(), ask.head()));
        for (FailedCheck check : failed) {
            Identity id = identity(check);
            if (!id.absent()) schedule(direct, id, new CheckRun(check.name(), check.conclusion(), id.log()));
        }
        if (ask.scope() == CheckScope.REQUIRED || ask.scope() == CheckScope.ALL && reserved.size() > 1) startDiscovery(failed);
        List<String> definitions = await(files, deadline - ask.budget().toNanos() / 2);
        return render(failed, definitions);
    }

    private Evidence render(List<FailedCheck> failed, List<String> definitions) throws InterruptedException {
        List<WorkReviewFixPrompt.Target> targets = new ArrayList<>();
        for (FailedCheck check : failed) {
            Identity id = identity(check);
            String message = id.absent() ? CheckDiagnostics.UNAVAILABLE : message(direct.entries.get(id));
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
            if (!id.absent()) expansions.computeIfAbsent(id, key -> submit(() -> expand(check, direct.entries.get(key))));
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

    /** A shared handle is fetched once. Direct and related uses can select different facts from the same tail. */
    private static final class View {
        private final Map<String, Future<List<String>>> scans = new HashMap<>();
        private final Map<Identity, Diagnostics> entries = new ConcurrentHashMap<>();
    }

    private synchronized void schedule(View view, Identity id, CheckRun job) {
        if (view.entries.containsKey(id)) return;
        if (!jobs.contains(id) && jobs.size() + anonymous >= MAX_JOBS) {
            overflow = true;
            return;
        }
        jobs.add(id);
        if (view == related && checkout == null)
            checkout = submit(() -> RelatedCheckFacts.from(source.fetchDiagnosticPaths(ask.repo(), ask.head())));
        Future<List<String>> log = id.log() == null ? EMPTY : view.scans.computeIfAbsent(id.log(), ref -> scan(job, view));
        Future<List<String>> places = id.annotation() == null ? EMPTY : annotations.computeIfAbsent(id.annotation(),
                ref -> submit(() -> CheckDiagnostics.places(ask.scrub(), source.fetchCheckAnnotations(ask.repo(), ref))));
        view.entries.put(id, new Diagnostics(log, places));
    }

    private Future<List<String>> scan(CheckRun job, View view) {
        Future<String> text = logs.computeIfAbsent(job.logRef(), ref -> submit(() -> tails.lines(job)));
        return submit(() -> {
            String lines = await(text, deadline);
            if (lines == null) return null;
            if (view == direct) return CheckDiagnostics.logFacts(ask.scrub(), lines);
            RelatedCheckFacts files = await(checkout, deadline);
            if (files != null) return new CheckLogScan(ask.scrub(), lines, files::verify).facts();
            // No tree is needed to establish that a generic exit code names no place.
            return CheckDiagnostics.logFacts(ask.scrub(), lines).isEmpty() ? List.of() : null;
        });
    }

    private static final Future<List<String>> EMPTY = CompletableFuture.completedFuture(List.of());

    /** Each direct job can start discovery as soon as both its handles answer, independently of slow peers. */
    private List<Job> expand(FailedCheck check, Diagnostics own) throws InterruptedException {
        if (!CheckDiagnostics.UNAVAILABLE.equals(message(own))) return List.of();
        if (ask.scope() == CheckScope.ALL && (tails.truncated(check.logRef())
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
            schedule(related, id, new CheckRun(job.name(), "failure", id.log()));
        }
        return List.copyOf(unique.values());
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
                    || CheckDiagnostics.UNAVAILABLE.equals(message(direct.entries.get(id)))) return false;
        }
        return true;
    }

    private synchronized void discoveryFailed() {
        if (ask.scope() == CheckScope.REQUIRED) logsKnown = false;
        incomplete();
    }

    private synchronized void incomplete() { complete = false; }

    private String message(Diagnostics read) throws InterruptedException {
        return message(read, direct);
    }

    private String message(Diagnostics read, View view) throws InterruptedException {
        List<String> facts = await(read.log(), deadline);
        List<String> places = await(read.annotations(), deadline);
        if (view == related && places != null && !places.isEmpty()) {
            RelatedCheckFacts files = await(checkout, deadline);
            places = files == null ? null : files.verified(places);
        }
        if (facts == null || places == null) incomplete();
        return CheckDiagnostics.message(facts == null ? List.of() : facts, places == null ? List.of() : places);
    }

    private String related(List<Job> found, List<String> definitions) throws InterruptedException {
        List<String> facts = new ArrayList<>();
        for (Job job : found) {
            Diagnostics read = related.entries.get(job.id());
            if (read == null) continue;
            String message = message(read, related);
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
        CheckLogNotice notice = tails.notice(logsKnown && !overflow ? logs.size() : -1);
        if (overflow || !fits(targets))
            return new Evidence(Outcome.INSUFFICIENT, List.of(), notice);
        if (targets.stream().allMatch(target -> CheckDiagnostics.UNAVAILABLE.equals(target.message())))
            return new Evidence(complete ? Outcome.UNLOCATED : Outcome.INSUFFICIENT, List.of(), notice);
        return new Evidence(Outcome.READY, List.copyOf(targets), notice);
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
