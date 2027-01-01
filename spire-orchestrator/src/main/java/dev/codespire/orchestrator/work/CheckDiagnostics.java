package dev.codespire.orchestrator.work;

import dev.codespire.contract.scm.CheckAnnotation;
import dev.codespire.secrets.SecretScrub;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * What a failed job's log says, as structure only: a source position with the tool's error code or a known phrase, or
 * the name of a failing test. The rest of the line is dropped, never quoted: an assertion message or a printed argument
 * can hold a credential no scrub knows. The repair has the repository and can run the check to see the whole text. A
 * line without a position or a test can explain an external failure but cannot locate code to repair.
 */
final class CheckDiagnostics {
    static final String UNAVAILABLE = "Diagnostics unavailable for this job.";
    static final String UNNAMED = "Job name withheld: it is not in the repository's CI files.";
    private static final int MAX_NAME = 160;
    private static final int MAX_TESTS = 16;
    private static final int MAX_DIAGNOSTICS = 4;
    static final int MAX_LINE = 240;
    static final int MAX_LINE_NUMBER = 999_999;
    private static final String TEST_FAILED = " FAILED";
    private static final Pattern OSC = Pattern.compile("\\x1b\\][^\\x07\\x1b]*(?:\\x07|\\x1b\\\\|$)");
    private static final Pattern TIME = Pattern.compile("\\[?(?:\\d{4}-\\d{2}-\\d{2}[T ])?\\d{2}:\\d{2}:\\d{2}(?:[.,]\\d+)?(?:Z|[+-]\\d\\d:?\\d\\d)?\\]?");
    /** Source extensions only: a host and port ("db.example.com:443") has the same shape. */
    private static final String FILE = "/?(?:[\\w.+-]++/)*+[\\w+-][\\w.+-]*\\.(?:java|kts?|scala|groovy|gradle|[cm]?[jt]sx?|vue|svelte|css|scss|html"
            + "|go|rs|py|rb|php|cs|swift|dart|exs?|lua|cc?|cpp|cxx|hh?|hpp|mm?|sql|sh|ya?ml|json|xml|toml|proto|tf|md)";
    private static final Pattern PATH = Pattern.compile(FILE);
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

    /** One dictionary per attempt, at most one MAX_LINE identifier per input line within
     * the byte budget. Group, step and job membership use the same compact indices. */
    static final class Facts {
        private final Map<String, Integer> ids;
        private final BitSet seen = new BitSet();
        private final List<String> tests = new ArrayList<>();
        private final List<String> diagnostics = new ArrayList<>();

        Facts() { this(new HashMap<>()); }

        Facts(Map<String, Integer> ids) { this.ids = ids; }

        void keep(String fact) {
            if (fact.endsWith(TEST_FAILED)) {
                int id = ids.computeIfAbsent(fact, key -> ids.size());
                if (!seen.get(id) && tests.size() < MAX_TESTS) tests.add(fact);
                seen.set(id);
            } else {
                diagnostics.remove(fact);
                if (diagnostics.size() == MAX_DIAGNOSTICS) diagnostics.removeFirst();
                diagnostics.add(fact);
            }
        }

        void include(Facts other) {
            // The first 16 of each set suffice for display. Union all bits for the count.
            other.tests.forEach(this::keep);
            seen.or(other.seen);
            other.diagnostics.forEach(this::keep);
        }

        void clear() {
            seen.clear();
            tests.clear();
            diagnostics.clear();
        }

        Log snapshot(Set<CheckCause> signals) {
            return new Log(List.copyOf(tests), List.copyOf(diagnostics), signals, seen.cardinality() - tests.size());
        }

        /** The verifier owns its dictionary exclusively. Once detached under the handle
         * lock it has no writer. Keep membership for the bounded cancellation overlap. */
        Verified detach() {
            return new Verified(snapshot(Set.of()), Collections.unmodifiableSet(ids.keySet()));
        }
    }

    record Verified(Log log, Set<String> names) {
        static final Verified EMPTY = new Verified(Log.EMPTY, Set.of());
    }

    record Log(List<String> tests, List<String> diagnostics, Set<CheckCause> signals, int omitted) {
        static final Log EMPTY = new Log(List.of(), List.of(), Set.of(), 0);

        boolean empty() { return tests.isEmpty() && diagnostics.isEmpty(); }

        CheckCause external(String conclusion) {
            if ("timed_out".equals(conclusion))
                return signals.stream().allMatch(signal -> signal == CheckCause.TIME_LIMIT)
                        ? CheckCause.TIME_LIMIT : CheckCause.UNKNOWN;
            if (!"failure".equals(conclusion) || signals.size() != 1) return CheckCause.UNKNOWN;
            return signals.iterator().next();
        }
    }

    record Diagnosis(CheckCause cause, String message) {
        static final Diagnosis UNKNOWN = new Diagnosis(CheckCause.UNKNOWN, UNAVAILABLE);
    }

    static Diagnosis diagnose(Log log, List<String> places, String conclusion) {
        String message = message(log, places);
        if (!UNAVAILABLE.equals(message)) return new Diagnosis(CheckCause.CODE, message);
        if (log == null || places == null || conclusion == null) return Diagnosis.UNKNOWN;
        CheckCause cause = log.external(conclusion);
        return cause.external() ? new Diagnosis(cause, cause.explanation()) : Diagnosis.UNKNOWN;
    }

    static String clean(SecretScrub scrub, String line) {
        return scrub.cleanDiagnosticLine(plain(line)).strip();
    }

    /** The line without terminal sequences, controls and timestamps. It can still hold a secret. */
    private static String plain(String line) {
        String text = UntrustedText.stripControls(OSC.matcher(line).replaceAll(""))
                .replaceAll("[\\p{Cf}]", "").replaceAll("[\\p{Zl}\\p{Zp}\\n\\t]", " ").replaceAll("`{4,}", "```");
        return TIME.matcher(text).replaceAll("");
    }

    /**
     * The parts of the job's name that stand word for word in the repository's own CI files, so the fixer can find the
     * job. A forge renders the name, and a workflow can compute any part of it, in brackets or not: what the files do
     * not hold is dropped, and a name of which nothing is left is {@link #UNNAMED}.
     */
    static String jobName(SecretScrub scrub, String name, List<String> definitions) {
        if (name == null || definitions == null) return UNNAMED;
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

    /** Skip plain progress lines without running the diagnostic patterns. A control can
     * split any of these tokens, so always normalize those lines before matching. */
    static String scrubbedFact(SecretScrub scrub, String line) {
        if (!line.contains("FAIL") && !line.contains("ERROR") && !line.contains(".")
                && line.chars().noneMatch(c -> c < 32 || c > 126)) return null;
        return fact(clean(scrub, line));
    }

    /** The annotated places that are source files, each once, under the same rules as a log line. */
    static List<String> places(SecretScrub scrub, List<CheckAnnotation> annotations) {
        Set<String> places = new LinkedHashSet<>();
        for (CheckAnnotation annotation : annotations) {
            String place = place(clean(scrub, annotation.path()), annotation.line());
            if (place != null) places.add(place);
        }
        return List.copyOf(places);
    }

    private static String place(String path, int line) {
        if (line <= 0 || line > MAX_LINE_NUMBER || !PATH.matcher(path).matches()) return null;
        String place = path + ":" + line + " error";
        return place.length() <= MAX_LINE ? place : null;
    }

    /** Test identifiers stand alone. Log positions take precedence over matching annotations. */
    static String message(Log log, List<String> annotations) {
        if (log == null) log = Log.EMPTY;
        List<String> places = annotations == null ? List.of() : annotations;
        List<String> diagnostics = log.diagnostics();
        Set<String> logFiles = diagnostics.stream().map(fact -> parts(fact)[0]).collect(Collectors.toSet());
        Set<String> told = diagnostics.stream().flatMap(fact -> placesOf(parts(fact)[0], places, logFiles).stream()
                .filter(place -> parts(fact)[1].equals(parts(place)[1]))).collect(Collectors.toSet());
        List<String> kept = new ArrayList<>(log.tests());
        kept.addAll(diagnostics);
        for (String place : places) {
            if (kept.size() == log.tests().size() + MAX_DIAGNOSTICS) break;
            if (!told.contains(place) && !kept.contains(place)) kept.add(place);
        }
        if (kept.isEmpty()) return UNAVAILABLE;
        if (log.omitted() > 0) kept.add(log.omitted() + " additional distinct failed test "
                + (log.omitted() == 1 ? "name" : "names") + " omitted.");
        return String.join("\n", kept);
    }

    /**
     * The places in the one annotated file the log's {@code file} names: that very path, else the only one that ends as it
     * does and that the log does not name itself. "src/a.ts" names neither of "app/src/a.ts" and "web/src/a.ts".
     */
    private static List<String> placesOf(String file, List<String> places, Set<String> logFiles) {
        List<String> exact = places.stream().filter(place -> file.equals(parts(place)[0])).toList();
        if (!exact.isEmpty()) return exact;
        List<String> alike = places.stream().filter(place -> sameEnd(file, parts(place)[0]) && !logFiles.contains(parts(place)[0])).toList();
        return alike.stream().map(place -> parts(place)[0]).distinct().count() == 1 ? alike : List.of();
    }

    /** A fact's file, then its line when it has one. */
    private static String[] parts(String fact) {
        return fact.split("[: ]");
    }

    /** A tool names a file from its own directory, or in full; an annotation from the repository's root. */
    private static boolean sameEnd(String one, String other) {
        return one.endsWith("/" + other) || other.endsWith("/" + one);
    }

    /** The structured part of one cleaned line, or null when it has none. */
    private static String fact(String line) {
        for (Pattern test : List.of(GO_TEST, TEST_FILE, JVM_TEST, SUREFIRE)) {
            Matcher failed = test.matcher(line);
            if (failed.find()) return failed.group("test") + TEST_FAILED;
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
