package dev.codespire.contract.review;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The optional header of a {@code .codespire.d/} rule file (review quality increment 4a, design §2):
 *
 * <pre>
 * ---
 * paths: ["**&#47;*.java"]   # load only when the pull request changes a matching path; absent = always
 * blocking: true           # a break of a rule here may be MAJOR; absent = false
 * ---
 * </pre>
 *
 * <p>A header that cannot be read is not an error: the file is then always loaded and non-blocking, and
 * {@code malformed} holds the one-line reason the review names. A rule file must never fail a review.
 *
 * <p>The globs are the subset {@code PathGlob} (spire-workspace) supports, matched the same way: {@code **} crosses
 * separators ({@code **}{@code /} also matches zero folders), {@code *} and {@code ?} stay within one segment, matching
 * ignores case, and braces or brackets are refused rather than taken literally. It is not reused from there because
 * that module brings JGit, which the review worker must not carry.
 */
public record RuleFileHeader(List<String> paths, boolean blocking, String malformed) {

    /** No header: always loaded, non-blocking. */
    public static final RuleFileHeader NONE = new RuleFileHeader(List.of(), false, null);

    private static final String FENCE = "---";

    public RuleFileHeader {
        paths = paths == null ? List.of() : List.copyOf(paths);
    }

    /** The header at the top of {@code text}; {@link #NONE} when the file does not start with {@code ---}. */
    public static RuleFileHeader parse(String text) {
        if (text == null) {
            return NONE;
        }
        String[] lines = (text.startsWith("﻿") ? text.substring(1) : text).split("\r?\n", -1);
        if (!lines[0].strip().equals(FENCE)) {
            return NONE;
        }
        int end = closingFence(lines);
        if (end < 0) {
            return malformed("the header has no closing ---");
        }
        return readKeys(lines, end);
    }

    /**
     * The lower-cased value of the {@code kind:} line in a closed header, or null when there is no header, the header
     * has no closing {@code ---}, or it has no {@code kind} key (review agents, spec §1). Read before the rule header,
     * so a file that says {@code kind: agent} is never a rule, whatever else its header holds.
     */
    public static String declaredKind(String text) {
        String[] lines = headerLines(text);
        if (lines == null) {
            return null;
        }
        for (String raw : lines) {
            String line = withoutComment(raw).strip();
            int colon = line.indexOf(':');
            if (colon > 0 && line.substring(0, colon).strip().equals("kind")) {
                return unquoted(line.substring(colon + 1).strip()).toLowerCase(java.util.Locale.ROOT);
            }
        }
        return null;
    }

    /** The value without one pair of surrounding quotes. */
    static String unquoted(String value) {
        boolean quoted = value.length() >= 2 && (value.charAt(0) == '"' || value.charAt(0) == '\'')
                && value.charAt(value.length() - 1) == value.charAt(0);
        return quoted ? value.substring(1, value.length() - 1) : value;
    }

    /** The lines of a header, without the fences; null when {@code text} has no closed header. */
    static String[] headerLines(String text) {
        if (text == null) {
            return null;
        }
        String[] lines = (text.startsWith("﻿") ? text.substring(1) : text).split("\r?\n", -1);
        if (!lines[0].strip().equals(FENCE)) {
            return null;
        }
        int end = closingFence(lines);
        return end < 0 ? null : java.util.Arrays.copyOfRange(lines, 1, end);
    }

    /** The text after a closed header, or the whole text when there is none. */
    static String bodyAfterHeader(String text) {
        String[] lines = (text.startsWith("﻿") ? text.substring(1) : text).split("\r?\n", -1);
        if (!lines[0].strip().equals(FENCE)) {
            return text;
        }
        int end = closingFence(lines);
        return end < 0 ? text : String.join("\n", java.util.Arrays.copyOfRange(lines, end + 1, lines.length));
    }

    /** The index of the line that closes the header, or -1. */
    private static int closingFence(String[] lines) {
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].strip().equals(FENCE)) {
                return i;
            }
        }
        return -1;
    }

    /** The {@code key: value} lines between the fences; the first problem makes the whole header malformed. */
    private static RuleFileHeader readKeys(String[] lines, int end) {
        List<String> paths = List.of();
        boolean blocking = false;
        for (int i = 1; i < end; i++) {
            String line = withoutComment(lines[i]).strip();
            if (line.isEmpty()) {
                continue;
            }
            int colon = line.indexOf(':');
            String key = colon < 0 ? "" : line.substring(0, colon).strip();
            String value = colon < 0 ? "" : line.substring(colon + 1).strip();
            String problem = colon < 0 ? "a header line is not \"key: value\"" : problemOf(key, value);
            if (problem != null) {
                return malformed(problem);
            }
            if (key.equals("paths")) {
                paths = quotedList(value);
            } else {
                blocking = value.equalsIgnoreCase("true");
            }
        }
        return new RuleFileHeader(paths, blocking, null);
    }

    /** Why one {@code key: value} line cannot be read, or null when it can. */
    private static String problemOf(String key, String value) {
        return switch (key) {
            case "paths" -> {
                List<String> globs = quotedList(value);
                yield globs == null ? "paths must be a list of quoted globs, like [\"**/*.java\"]" : unsupportedGlob(globs);
            }
            case "blocking" -> value.equalsIgnoreCase("true") || value.equalsIgnoreCase("false") ? null
                    : "blocking must be true or false";
            default -> "the header key \"" + key + "\" is unknown (only paths and blocking are read)";
        };
    }

    /** Why the first glob that cannot be matched is refused, or null when all can. */
    private static String unsupportedGlob(List<String> globs) {
        for (String glob : globs) {
            try {
                glob(glob);
            } catch (IllegalArgumentException e) {
                return "the paths glob \"" + glob + "\" is not supported: " + e.getMessage();
            }
        }
        return null;
    }

    /** True when no {@code paths} were given, or any glob matches any of the changed paths. */
    public boolean matchesAny(Collection<String> changedPaths) {
        if (paths.isEmpty()) {
            return true;
        }
        for (String glob : paths) {
            Pattern pattern = glob(glob);
            for (String path : changedPaths) {
                if (path != null && pattern.matcher(normalize(path)).matches()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static RuleFileHeader malformed(String reason) {
        return new RuleFileHeader(List.of(), false, reason);
    }

    /**
     * The glob as a pattern over a {@code /}-separated repository path.
     *
     * @throws IllegalArgumentException on an empty glob, braces or brackets
     */
    static Pattern glob(String glob) {
        if (glob.isBlank()) {
            throw new IllegalArgumentException("it is empty");
        }
        for (char refused : new char[] {'{', '}', '[', ']'}) {
            if (glob.indexOf(refused) >= 0) {
                throw new IllegalArgumentException("braces and brackets are not supported; list each glob");
            }
        }
        String g = normalize(glob);
        StringBuilder re = new StringBuilder();
        for (int i = 0; i < g.length(); i++) {
            char c = g.charAt(i);
            if (c == '*' && i + 1 < g.length() && g.charAt(i + 1) == '*') {
                boolean folders = i + 2 < g.length() && g.charAt(i + 2) == '/';
                re.append(folders ? "(?:.*/)?" : ".*");
                i += folders ? 2 : 1;
            } else if (c == '*') {
                re.append("[^/]*");
            } else if (c == '?') {
                re.append("[^/]");
            } else {
                re.append(Pattern.quote(String.valueOf(c)));
            }
        }
        return Pattern.compile(re.toString(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    private static String normalize(String path) {
        String p = path.strip().replace('\\', '/');
        while (p.startsWith("./") || p.startsWith("/")) {
            p = p.substring(p.startsWith("./") ? 2 : 1);
        }
        return p;
    }

    /** The line up to a {@code #} that is outside quotes. */
    static String withoutComment(String line) {
        char quote = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quote != 0) {
                quote = c == quote ? 0 : quote;
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '#') {
                return line.substring(0, i);
            }
        }
        return line;
    }

    /** {@code ["a", 'b']} as a list; null when the value is not a bracketed list of quoted strings. */
    static List<String> quotedList(String value) {
        if (!value.startsWith("[") || !value.endsWith("]")) {
            return null;
        }
        String inner = value.substring(1, value.length() - 1).strip();
        List<String> items = new ArrayList<>();
        int i = 0;
        while (i < inner.length()) {
            char quote = inner.charAt(i);
            if (quote != '"' && quote != '\'') {
                return null;
            }
            int close = inner.indexOf(quote, i + 1);
            if (close < 0) {
                return null;
            }
            items.add(inner.substring(i + 1, close));
            i = close + 1;
            while (i < inner.length() && Character.isWhitespace(inner.charAt(i))) {
                i++;
            }
            if (i < inner.length()) {
                if (inner.charAt(i) != ',') {
                    return null;
                }
                i++;
                while (i < inner.length() && Character.isWhitespace(inner.charAt(i))) {
                    i++;
                }
            }
        }
        return items;
    }
}
