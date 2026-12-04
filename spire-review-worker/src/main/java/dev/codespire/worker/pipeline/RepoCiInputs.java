package dev.codespire.worker.pipeline;

import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.scm.CheckRun;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ScanningAlert;
import dev.codespire.contract.scm.ScmApiException;
import org.jboss.logging.Logger;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The head commit's CI state and the open code scanning alerts, read at diff-fetch where the SCM credential is, as
 * context items (review quality increment 6a). Like the rule files, they reach the aggregator as data because it holds
 * no SCM credential.
 *
 * <p>Trust: a check's name and conclusion are given on every pull request. A log tail and an alert are built from the
 * pull request's own code, so a fork pull request gets neither; on a same-repository pull request they are still
 * author-controlled, so each has a hard cap and the prompt fences them like every other context item.
 *
 * <p>Nothing here fails the review. A read that is refused or fails becomes one {@link ContextItem#INPUT_NOT_READ}
 * item, which the posted summary lists and the model never sees; its text names the input and, for a refusal, the
 * permission the credential needs. An exception's message is never quoted: it may carry the forge's answer.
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

    private RepoCiInputs() {
    }

    /**
     * The CI checks, then up to {@link #MAX_LOGS} failed checks' log tails and the alerts on {@code changedPaths}
     * unless {@code untrusted}, then one note per input not read.
     */
    static List<ContextItem> read(DiffSource source, RepoRef repo, long prId, String commit,
                                  List<String> changedPaths, boolean untrusted) {
        List<ContextItem> items = new ArrayList<>();
        List<ContextItem> notes = new ArrayList<>();
        List<CheckRun> checks = List.of();
        try {
            checks = source.fetchCheckRuns(repo, commit);
        } catch (RuntimeException e) {
            notes.add(note("CI checks", "The CI checks were not read: " + why(e, "`checks: read`") + "."));
            LOG.infof("CI checks not read for %s#%d: %s", repo.full(), prId, e.getClass().getSimpleName());
        }
        if (checks != null && !checks.isEmpty()) {
            items.add(new ContextItem(ContextItem.CI_CHECKS, "Checks on commit " + shortSha(commit), checksBody(checks),
                    null));
        }
        if (untrusted) {
            // A fork's log and alerts are built from the fork's own code: its names and conclusions only.
            items.addAll(notes);
            return items;
        }
        int logs = 0;
        for (CheckRun check : checks == null ? List.<CheckRun>of() : checks) {
            if (logs == MAX_LOGS) {
                break;
            }
            if (!check.failed() || check.logRef() == null) {
                continue;
            }
            logs++;
            try {
                String tail = source.fetchCheckLogTail(repo, check, LOG_READ_BYTES);
                if (tail != null && !tail.isBlank()) {
                    items.add(new ContextItem(ContextItem.CI_LOG, check.name(), cleanTail(tail), null));
                }
            } catch (RuntimeException e) {
                notes.add(note("CI log", "The log of check " + code(check.name()) + " was not read: "
                        + why(e, "`actions: read`") + "."));
                LOG.infof("CI log not read for %s#%d: %s", repo.full(), prId, e.getClass().getSimpleName());
            }
        }
        try {
            Set<String> changed = Set.copyOf(changedPaths);
            List<ScanningAlert> alerts = source.fetchScanningAlerts(repo, prId).stream()
                    .filter(a -> changed.contains(a.path())).limit(MAX_ALERTS).toList();
            for (ScanningAlert alert : alerts) {
                items.add(new ContextItem(ContextItem.SCANNING_ALERT, alertTitle(alert),
                        cut(alert.message() == null ? "" : alert.message().strip(), ALERT_CHARS), null));
            }
        } catch (RuntimeException e) {
            notes.add(note("Code scanning alerts", "The code scanning alerts were not read: "
                    + why(e, "`security_events: read`") + "."));
            LOG.infof("Code scanning alerts not read for %s#%d: %s", repo.full(), prId,
                    e.getClass().getSimpleName());
        }
        items.addAll(notes);
        return items;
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
        return "the read failed (" + e.getClass().getSimpleName() + ")";
    }

    private static ContextItem note(String input, String text) {
        return new ContextItem(ContextItem.INPUT_NOT_READ, input, text, null);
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
