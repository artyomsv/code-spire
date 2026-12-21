package dev.codespire.orchestrator.work;

import dev.codespire.contract.scm.LogTail;
import dev.codespire.secrets.SecretScrub;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

/** Select only concrete failures. Never pass a raw tail, an environment dump or a generic exit code to a build. */
final class CheckDiagnostics {
    static final int TAIL_BYTES = 16_384;
    static final String UNAVAILABLE = "Diagnostics unavailable for this job.";
    private static final Pattern OSC = Pattern.compile("\\x1b\\][^\\x07\\x1b]*(?:\\x07|\\x1b\\\\|$)");
    private static final Pattern TIME = Pattern.compile("\\[?(?:\\d{4}-\\d{2}-\\d{2}[T ])?\\d{2}:\\d{2}:\\d{2}(?:[.,]\\d+)?(?:Z|[+-]\\d\\d:?\\d\\d)?\\]?");
    private static final Pattern ERROR = Pattern.compile(
            "(?i)(?:\\b(?:error|fatal|[\\w.]+(?:Error|Exception))\\b[: ]+|\\bTS\\d+:|cannot find symbol|"
            + "cannot resolve |undefined reference |expected .+ (?:but|received) |assertion failed:?)\\s*['\"<>]?[\\w./-].{2,}"
            + "|\\b(?:FAIL(?:ED)? +[\\w./-]+[.:/][\\w./-]+|[\\w.]+Test(?:[.# >]+[\\w()]+){0,8} +FAILED)\\b");
    private static final Pattern GENERIC = Pattern.compile(
            "(?i)exit(?:ed)? (?:with )?(?:code|status)|process completed|command failed|job failed|build failed|"
            + "failed (?:to run|with)|see (?:above|log)|\\berror:? +(?:failure|failed|unknown|error|\\d+|no details)\\W*$");

    private CheckDiagnostics() {}

    static String clean(SecretScrub scrub, String line) {
        String text = UntrustedText.stripControls(OSC.matcher(line).replaceAll(""))
                .replaceAll("[\\p{Cf}]", "").replaceAll("[\\p{Zl}\\p{Zp}\\n\\t]", " ").replaceAll("`{4,}", "```");
        return scrub.cleanDiagnosticLine(TIME.matcher(text).replaceAll("")).strip();
    }

    static String message(SecretScrub scrub, LogTail tail) {
        if (tail == null || !tail.reachedEnd() || tail.text() == null || tail.text().length() > TAIL_BYTES)
            return UNAVAILABLE;
        String[] lines = tail.text().split("\\R");
        List<String> kept = new ArrayList<>();
        int remaining = 1024;
        for (int i = lines.length - 1; i >= Math.max(0, lines.length - 100) && kept.size() < 4; i--) {
            if (lines[i].length() > 768) continue;
            String line = clean(scrub, lines[i]);
            if (line.length() > remaining || GENERIC.matcher(line).find() || !ERROR.matcher(line).find()) continue;
            kept.add(line);
            remaining -= line.length() + 1;
        }
        Collections.reverse(kept);
        return kept.isEmpty() ? UNAVAILABLE : String.join("\n", kept);
    }
}
