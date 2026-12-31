package dev.codespire.orchestrator.work;

import dev.codespire.secrets.SecretScrub;
import java.util.EnumSet;
import java.util.Set;
import java.util.regex.Pattern;

/** Reverse scan of one job. Keep only signals, including a transfer's immediately following network error. */
final class CheckSignals {
    private static final Pattern POSSIBLE = Pattern.compile(
            "(?i)runner|job|download|fetch|transfer|could not (?:get|head)|timed? ?out|reset|refused"
            + "|assertion|compilation|tests? failed|task|failed to execute goal");
    // Reduce dependency URLs to a noun before the scrub removes URLs. Never retain the host, path or query.
    private static final Pattern ARTIFACT = Pattern.compile("(?i)https?://[^\\s?'\"]+\\.(?:jar|pom|module|aar|tgz)(?:\\?\\S*)?(?=['\"\\s]|$)");
    private static final Pattern TRANSFER = Pattern.compile(
            "(?i)\\b(?:(?:could not|failed to|unable to) (?:download|fetch|transfer) (?:the |a )?"
            + "(?:gradle |maven )?(?:plugin|dependency|artifact|module|\\S+\\.(?:jar|pom|zip))"
            + "|could not (?:GET|HEAD) ['\"]?artifact)\\b");
    private static final Pattern PROGRESS = Pattern.compile(
            "(?i)\\b(?:downloading|fetching) (?:a |the )?(?:gradle )?(?:plugin|dependency|artifact)\\b");
    private static final Pattern NETWORK = Pattern.compile(
            "(?i)\\b(?:(?:connect(?:ion)?|read|socket|request) (?:timed out|timeout)|connection (?:reset|refused)"
            + "|SocketTimeoutException|ConnectTimeoutException|ETIMEDOUT)\\b");
    private static final String PREFIX = "(?i)^(?:(?:##\\[error\\]|error:|\\[error\\])\\s*)?(?:the )?";
    private static final Pattern RUNNER = Pattern.compile(PREFIX
            + "(?:(?:hosted |self-hosted )?runner (?:has )?lost (?:the )?communication with (?:the )?server"
            + "|lost connection to (?:the )?runner|runner (?:was disconnected|lost connection to (?:the )?server))\\b");
    private static final Pattern LIMIT = Pattern.compile(PREFIX
            + "job (?:has )?(?:exceeded (?:the |its )?(?:maximum )?(?:execution )?time limit"
            + "|running on runner .{1,120} has exceeded the maximum execution time|timed out after \\d+ minutes?)\\b");
    private static final Pattern CONFLICT = Pattern.compile("(?i)\\b(?:AssertionError|assertion failed|compilation failed|tests? failed)\\b");

    private static final Pattern TASK_FAILURE = Pattern.compile(
            "(?i)\\b(?:execution failed for task|task\\s+\\S+\\s+failed|failed to execute goal)\\b");

    private final Set<CheckCause> causes = EnumSet.noneOf(CheckCause.class);
    private boolean network;
    private boolean laterTaskFailed;

    void line(SecretScrub scrub, String raw) {
        boolean following = network;
        network = false;
        if (!POSSIBLE.matcher(raw).find()) return;
        String line = CheckDiagnostics.clean(scrub, ARTIFACT.matcher(raw).replaceAll("artifact"));
        network = NETWORK.matcher(line).find();
        if (!laterTaskFailed && ((network || following) && TRANSFER.matcher(line).find()
                || network && PROGRESS.matcher(line).find()))
            causes.add(CheckCause.DEPENDENCY_TRANSFER);
        laterTaskFailed |= TASK_FAILURE.matcher(line).find();
        if (RUNNER.matcher(line).find()) causes.add(CheckCause.RUNNER_LOST);
        if (LIMIT.matcher(line).find()) causes.add(CheckCause.TIME_LIMIT);
        if (CONFLICT.matcher(line).find()) causes.add(CheckCause.UNKNOWN);
    }

    void boundary() { network = false; }

    void include(CheckSignals group) {
        if (laterTaskFailed) group.causes.remove(CheckCause.DEPENDENCY_TRANSFER);
        causes.addAll(group.causes);
        laterTaskFailed |= group.laterTaskFailed;
    }

    void clear() {
        causes.clear();
        laterTaskFailed = false;
        boundary();
    }

    Set<CheckCause> result() { return Set.copyOf(causes); }
}
