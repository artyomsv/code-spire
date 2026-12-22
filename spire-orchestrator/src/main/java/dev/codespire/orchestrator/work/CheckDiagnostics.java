package dev.codespire.orchestrator.work;

import dev.codespire.contract.scm.LogTail;
import dev.codespire.secrets.SecretScrub;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * What a failed job's log says, as structure only: a source position with the tool's error code or a known phrase, or
 * the name of a failing test. The rest of the line is dropped, never quoted: an assertion message or a printed argument
 * can hold a credential no scrub knows. The repair has the repository and can run the check to see the whole text. A
 * line without a position or a test, such as "step failed" or an exit code, is not evidence.
 */
final class CheckDiagnostics {
    static final int TAIL_BYTES = 16_384;
    static final String UNAVAILABLE = "Diagnostics unavailable for this job.";
    static final String UNNAMED = "Job name withheld: it is not in the repository's CI files.";
    private static final int MAX_NAME = 160;
    private static final int MAX_LINES = 4;
    private static final int MAX_LINE = 240;
    private static final Pattern OSC = Pattern.compile("\\x1b\\][^\\x07\\x1b]*(?:\\x07|\\x1b\\\\|$)");
    private static final Pattern TIME = Pattern.compile("\\[?(?:\\d{4}-\\d{2}-\\d{2}[T ])?\\d{2}:\\d{2}:\\d{2}(?:[.,]\\d+)?(?:Z|[+-]\\d\\d:?\\d\\d)?\\]?");
    /** Source extensions only: a host and port ("db.example.com:443") has the same shape. */
    private static final String FILE = "/?(?:[\\w.+-]++/)*+[\\w+-][\\w.+-]*\\.(?:java|kts?|scala|groovy|gradle|[cm]?[jt]sx?|vue|svelte|css|scss|html"
            + "|go|rs|py|rb|php|cs|swift|dart|exs?|lua|cc?|cpp|cxx|hh?|hpp|mm?|sql|sh|ya?ml|json|xml|toml|proto|tf|md)";
    private static final Pattern POSITION = Pattern.compile(
            "(?<![\\w./-])(?<file>" + FILE + ")(?::\\[?|\\()(?<line>\\d{1,6})(?:[:,](?<column>\\d{1,5}))?[)\\]]?(?<colon>:)?");
    private static final Pattern PYTHON = Pattern.compile("\\bFile \"(?<file>" + FILE + ")\", line (?<line>\\d{1,6})");
    /** The class that starts the line. What follows " > " is a display name, which can quote a value even in one word. */
    private static final Pattern JVM_TEST = Pattern.compile("^(?<test>[\\w.$]{1,120}(?:Tests?|IT|Spec))(?:[ (].*)? ?FAILED\\b");
    /** The method counts only with the line number the reporter puts after a real one; else the class alone. */
    private static final Pattern SUREFIRE = Pattern.compile(
            "^\\[ERROR\\]\\s+(?<test>[\\w.$]{1,120}(?:Tests?|IT)(?:[.#]\\w{1,80}:\\d{1,6}\\b)?)(?![\\w$])");
    /** A job's matrix values, which a workflow can compute from anything. */
    private static final Pattern MATRIX = Pattern.compile("\\s*\\([^()]*\\)");
    private static final Pattern TEST_FILE = Pattern.compile("\\bFAIL(?:ED)?\\s+(?<test>" + FILE + "(?:::\\w{1,80}){0,3})");
    private static final Pattern GO_TEST = Pattern.compile("^--- FAIL: (?<test>Test\\w{0,120})");
    private static final Pattern ERROR = Pattern.compile("(?i)\\b(?:error|fatal)\\b");
    private static final Pattern NOTICE = Pattern.compile("(?i)\\b(?:warning|warn|note|info|debug|trace)\\b");
    private static final Pattern CODE = Pattern.compile("\\b(?:TS|CS|E|SC|DL)\\d{3,5}\\b|\\b[A-Z][A-Za-z]{1,60}(?:Error|Exception)\\b");
    private static final Pattern PHRASE = Pattern.compile("(?i)\\b(?:cannot find symbol|cannot find module|cannot find name|cannot resolve"
            + "|incompatible types|type mismatch|mismatched types|undefined reference|undefined|unresolved reference|declared and not used"
            + "|imported and not used|is not used|cannot use|does not exist|no such file|missing return|syntax error|unexpected token"
            + "|assertion failed|expected)\\b");

    private CheckDiagnostics() {}

    static String clean(SecretScrub scrub, String line) {
        String text = UntrustedText.stripControls(OSC.matcher(line).replaceAll(""))
                .replaceAll("[\\p{Cf}]", "").replaceAll("[\\p{Zl}\\p{Zp}\\n\\t]", " ").replaceAll("`{4,}", "```");
        return scrub.cleanDiagnosticLine(TIME.matcher(text).replaceAll("")).strip();
    }

    /**
     * The parts of the job's name that stand word for word in the repository's own CI files, so the fixer can find the
     * job. A forge renders the name, and a workflow can compute any part of it, in brackets or not: what the files do
     * not hold is dropped, and a name of which nothing is left is {@link #UNNAMED}.
     */
    static String jobName(SecretScrub scrub, String name, List<String> definitions) {
        String whole = clean(scrub, name); // a job can be called "tests (docker)" without any matrix
        String kept = held(whole, definitions) ? whole : Arrays.stream(withoutMatrix(whole).split(" / ")).map(String::strip)
                .filter(part -> held(part, definitions)).collect(Collectors.joining(" / "));
        return kept.isEmpty() || kept.length() > MAX_NAME ? UNNAMED : kept;
    }

    /** {@code part} stands in a file as whole words: "a" inside "main" is not the name "a". */
    private static boolean held(String part, List<String> definitions) {
        Pattern words = Pattern.compile("(?<![\\w-])" + Pattern.quote(part) + "(?![\\w-])");
        return !part.isBlank() && definitions.stream().anyMatch(file -> words.matcher(file).find());
    }

    /** GitHub writes a matrix job as "test (value, value)"; the file holds "test". */
    private static String withoutMatrix(String name) {
        String kept = name;
        for (String before = ""; !before.equals(kept); ) {
            before = kept;
            kept = MATRIX.matcher(kept).replaceAll("");
        }
        int open = kept.indexOf('('); // GitHub cuts a long name, and its closing bracket with it
        return (open < 0 ? kept : kept.substring(0, open)).strip();
    }

    static String message(SecretScrub scrub, LogTail tail) {
        if (tail == null || !tail.reachedEnd() || tail.text() == null || tail.text().length() > TAIL_BYTES)
            return UNAVAILABLE;
        String[] lines = tail.text().split("\\R");
        List<String> kept = new ArrayList<>();
        for (int i = lines.length - 1; i >= Math.max(0, lines.length - 100) && kept.size() < MAX_LINES; i--) {
            String fact = lines[i].length() > 768 ? null : fact(clean(scrub, lines[i]));
            if (fact != null && fact.length() <= MAX_LINE && !kept.contains(fact)) kept.add(fact);
        }
        Collections.reverse(kept);
        return kept.isEmpty() ? UNAVAILABLE : String.join("\n", kept);
    }

    /** The structured part of one cleaned line, or null when it has none. */
    static String fact(String line) {
        for (Pattern test : List.of(GO_TEST, TEST_FILE, JVM_TEST, SUREFIRE)) {
            Matcher failed = test.matcher(line);
            if (failed.find()) return failed.group("test") + " FAILED";
        }
        Matcher python = PYTHON.matcher(line);
        if (python.find()) return python.group("file") + ":" + python.group("line") + " error";
        Matcher position = POSITION.matcher(line);
        return position.find() && fails(line, position) ? at(position) + " error" + detail(line) : null;
    }

    /** The line reports an error at the position, rather than a warning or one frame of a stack trace. */
    private static boolean fails(String line, Matcher position) {
        if (ERROR.matcher(line).find()) return true;
        if (NOTICE.matcher(line).find()) return false;
        // "./main.go:10:2: undefined: NewClient": a compiler that writes the position first and no word for "error".
        boolean leads = line.substring(0, position.start()).chars().noneMatch(Character::isLetterOrDigit);
        return leads && (position.group("colon") != null || line.startsWith("-->")) || CODE.matcher(line).find();
    }

    private static String at(Matcher position) {
        String column = position.group("column");
        return position.group("file") + ":" + position.group("line") + (column == null ? "" : ":" + column);
    }

    private static String detail(String line) {
        Matcher code = CODE.matcher(line);
        if (code.find()) return " " + code.group();
        Matcher phrase = PHRASE.matcher(line);
        return phrase.find() ? ": " + phrase.group().toLowerCase(java.util.Locale.ROOT) : "";
    }
}
