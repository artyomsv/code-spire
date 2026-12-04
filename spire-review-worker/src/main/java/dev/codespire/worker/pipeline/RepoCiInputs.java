package dev.codespire.worker.pipeline;

import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.scm.CheckRun;
import dev.codespire.contract.scm.LogTail;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ScanningAlert;
import dev.codespire.contract.scm.ScmApiException;
import org.jboss.logging.Logger;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * The head commit's CI state and the open code scanning alerts, read at diff-fetch where the SCM credential is, as
 * context items (review quality increment 6a). Like the rule files, they reach the aggregator as data because it holds
 * no SCM credential.
 *
 * <p>Trust: a check's name and conclusion are given on every pull request. A log tail and an alert are built from the
 * pull request's own code, so only a pull request with positive evidence of being from the same repository gets them;
 * on one they are still author-controlled, so each has a hard cap and the prompt fences them like every other context
 * item.
 *
 * <p>Nothing here fails the review. A read that is refused, fails or cannot reach a log's end becomes one
 * {@link ContextItem#INPUT_NOT_READ} item, which the posted summary lists and the model never sees; its text names the
 * input and, for a refusal, the permission the credential needs. An exception's message is never quoted: it may carry
 * the forge's answer. Each of the four reads fails on its own, so one refusal never loses another's answer.
 */
final class RepoCiInputs {

    private static final Logger LOG = Logger.getLogger(RepoCiInputs.class);

    /** Checks listed; the rest are counted in one line. */
    static final int MAX_CHECKS = 60;

    /** Failed checks whose log tail is read. */
    static final int MAX_LOGS = 3;

    /** Bytes read from the end of a log, before the cleanup and the line cap below. */
    static final int LOG_READ_BYTES = 64 * 1024;

    /** Lines kept from the end of a log. */
    static final int LOG_LINES = 80;

    /** Characters kept from those lines. */
    static final int LOG_CHARS = 6_000;

    /** Alerts listed, on the changed files only. */
    static final int MAX_ALERTS = 30;

    /** Characters kept from an alert's message. */
    static final int ALERT_CHARS = 600;

    /** A terminal colour or cursor sequence. */
    private static final Pattern ANSI = Pattern.compile("\u001B\\[[0-9;?]*[ -/]*[@-~]");

    /** The timestamp GitHub Actions writes at the start of every log line. */
    private static final Pattern TIMESTAMP = Pattern.compile("(?m)^\\d{4}-\\d\\d-\\d\\dT[0-9:.]+Z ");

    private static final Input CHECKS = new Input("CI checks", "The CI checks were not read", "`checks: read`");

    private static final Input STATUSES = new Input("Commit statuses", "The commit statuses were not read",
            "`statuses: read`");

    private static final Input ALERTS = new Input("Code scanning alerts", "The code scanning alerts were not read",
            "`security_events: read`");

    /** Whether the pull request may have its logs and alerts read: only with positive evidence of no fork. */
    enum Trust { SAME_REPOSITORY, UNTRUSTED }

    /** What one diff-fetch asks for. */
    record Request(RepoRef repo, long prId, String commit, List<String> changedPaths, Trust trust) {
    }

    /** One read and the words its note uses: the input's name, the note's opening, the permission it needs. */
    private record Input(String name, String notRead, String permission) {
    }

    private final DiffSource source;
    private final Request request;
    private final List<ContextItem> items = new ArrayList<>();
    private final List<ContextItem> notes = new ArrayList<>();

    private RepoCiInputs(DiffSource source, Request request) {
        this.source = source;
        this.request = request;
    }

    /** The CI checks, then (same repository only) failed checks' log tails and the alerts, then the notes. */
    static List<ContextItem> read(DiffSource source, Request request) {
        return new RepoCiInputs(source, request).collect();
    }

    private List<ContextItem> collect() {
        List<CheckRun> checks = checks();
        if (request.trust() == Trust.SAME_REPOSITORY) {
            logs(checks);
            alerts();
        }
        items.addAll(notes);
        return List.copyOf(items);
    }

    /** The check runs, then the commit statuses whose name no check run has, as one item. */
    private List<CheckRun> checks() {
        List<CheckRun> runs = new ArrayList<>(readList(() -> source.fetchCheckRuns(request.repo(), request.commit()),
                CHECKS));
        Set<String> names = new HashSet<>(runs.stream().map(CheckRun::name).toList());
        for (CheckRun status : readList(() -> source.fetchCommitStatuses(request.repo(), request.commit()), STATUSES)) {
            if (names.add(status.name())) {
                runs.add(status);
            }
        }
        if (!runs.isEmpty()) {
            items.add(new ContextItem(ContextItem.CI_CHECKS, "Checks on commit " + shortSha(request.commit()),
                    checksBody(runs), null));
        }
        return runs;
    }

    /** Up to {@link #MAX_LOGS} failed checks that have a log. */
    private void logs(List<CheckRun> checks) {
        checks.stream().filter(check -> check.failed() && check.logRef() != null).limit(MAX_LOGS).forEach(this::log);
    }

    private void log(CheckRun check) {
        try {
            LogTail tail = source.fetchCheckLogTail(request.repo(), check, LOG_READ_BYTES);
            if (tail == null || tail.text() == null || tail.text().isBlank()) {
                return;
            }
            if (!tail.reachedEnd()) {
                // A middle of the log is not its end: naming it as the failure would mislead (review of PR #493).
                note("CI log", "The end of the log of check " + code(check.name())
                        + " was not read: the log is longer than the reviewer reads.");
                return;
            }
            items.add(new ContextItem(ContextItem.CI_LOG, check.name(), cleanTail(tail.text()), null));
        } catch (RuntimeException e) {
            note("CI log", "The log of check " + code(check.name()) + " was not read: " + why(e, "`actions: read`")
                    + ".");
            LOG.infof("CI log not read for %s#%d: %s", request.repo().full(), request.prId(),
                    e.getClass().getSimpleName());
        }
    }

    /** The open alerts on the changed files, at most {@link #MAX_ALERTS}. */
    private void alerts() {
        Set<String> changed = Set.copyOf(request.changedPaths());
        readList(() -> source.fetchScanningAlerts(request.repo(), request.prId()), ALERTS).stream()
                .filter(alert -> changed.contains(alert.path())).limit(MAX_ALERTS)
                .forEach(alert -> items.add(new ContextItem(ContextItem.SCANNING_ALERT, alertTitle(alert),
                        cut(alert.message() == null ? "" : alert.message().strip(), ALERT_CHARS), null)));
    }

    /** A read's answer, or none and a note when it fails. */
    private <T> List<T> readList(Supplier<List<T>> read, Input input) {
        try {
            List<T> answer = read.get();
            return answer == null ? List.of() : answer;
        } catch (RuntimeException e) {
            note(input.name(), input.notRead() + ": " + why(e, input.permission()) + ".");
            LOG.infof("%s not read for %s#%d: %s", input.name(), request.repo().full(), request.prId(),
                    e.getClass().getSimpleName());
            return List.of();
        }
    }

    private void note(String input, String text) {
        notes.add(new ContextItem(ContextItem.INPUT_NOT_READ, input, text, null));
    }

    /** One line per check, {@code - name: conclusion}, the first {@link #MAX_CHECKS} in the forge's order. */
    static String checksBody(List<CheckRun> checks) {
        StringBuilder out = new StringBuilder();
        int listed = Math.min(MAX_CHECKS, checks.size());
        for (int i = 0; i < listed; i++) {
            CheckRun check = checks.get(i);
            out.append("- ").append(oneLine(check.name())).append(": ").append(check.conclusion()).append('\n');
        }
        if (checks.size() > listed) {
            out.append("- and ").append(checks.size() - listed).append(" more checks\n");
        }
        return out.toString().stripTrailing();
    }

    /** The last {@link #LOG_LINES} lines, colour codes and line timestamps removed, at most {@link #LOG_CHARS}. */
    static String cleanTail(String tail) {
        String clean = TIMESTAMP.matcher(ANSI.matcher(tail.replace("\r\n", "\n")).replaceAll("")).replaceAll("");
        List<String> lines = Arrays.asList(clean.strip().split("\n", -1));
        String kept = String.join("\n", lines.subList(Math.max(0, lines.size() - LOG_LINES), lines.size()));
        return kept.length() <= LOG_CHARS ? kept : kept.substring(kept.length() - LOG_CHARS);
    }

    private static String alertTitle(ScanningAlert alert) {
        return oneLine(alert.tool()) + " " + oneLine(alert.rule())
                + (alert.severity() == null ? "" : " (" + oneLine(alert.severity()) + ")")
                + " at " + oneLine(alert.path()) + (alert.line() > 0 ? ":" + alert.line() : "");
    }

    /** Why a read did not happen, in words, never the exception's text. */
    private static String why(RuntimeException e, String permission) {
        if (e instanceof ScmApiException api && (api.status() == 401 || api.status() == 403)) {
            return "the forge refused the reviewer's credential (it needs " + permission + ")";
        }
        if (e instanceof ScmApiException api && api.status() == 408) {
            return "it did not arrive in time";
        }
        return "the read failed (" + e.getClass().getSimpleName() + ")";
    }

    /** A name as a code span in a note: it is written by the repository's CI configuration. */
    private static String code(String name) {
        return "`" + oneLine(name).replace("`", "'") + "`";
    }

    private static String oneLine(String text) {
        return text == null ? "" : text.replaceAll("[\\r\\n\\t]+", " ").strip();
    }

    private static String cut(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max) + " [cut]";
    }

    private static String shortSha(String commit) {
        return commit == null ? "" : commit.substring(0, Math.min(12, commit.length()));
    }
}
