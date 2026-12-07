package dev.codespire.contract.llm;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * A separate repository agent's diff slice on a harness (review agents, increment 3, Decision 4): its {@code paths}
 * globs as a git pathspec the prompt appends to the diff command. The prompt is the only channel to the agent's shell,
 * so a glob reaches it only when every character is plain, and only when git's glob magic selects exactly the paths
 * {@code RepoAgent.matchesAny} selects; otherwise the agent reviews the whole diff. Pure.
 */
public final class AgentPathspec {

    /** The characters a glob may use to be passed to git: no quote, space, shell or pathspec magic. */
    private static final Pattern SAFE = Pattern.compile("[A-Za-z0-9._/*?-]+");

    /** A pathspec with no wildcard also selects everything under a folder of that name, which selection never does. */
    private static final Pattern WILDCARD = Pattern.compile("[*?]");

    private AgentPathspec() {
    }

    /**
     * {@code " -- ':(glob,icase)a' ':(glob,icase)b'"} for globs git reads as selection does, {@code ""} for none, or
     * empty when any glob is not one. Case is ignored, as {@code RepoAgent.matchesAny} ignores it when it selects the
     * agent, so a change the agent was chosen for is never left out of its diff.
     */
    public static Optional<String> of(List<String> globs) {
        if (globs == null || globs.isEmpty()) {
            return Optional.of("");
        }
        StringBuilder pathspec = new StringBuilder(" --");
        for (String glob : globs) {
            Optional<String> translated = translated(glob);
            if (translated.isEmpty()) {
                return Optional.empty();
            }
            pathspec.append(" ':(glob,icase)").append(translated.orElseThrow()).append('\'');
        }
        return Optional.of(pathspec.toString());
    }

    /**
     * The glob normalized as {@code RuleFileHeader.glob} normalizes it, when git's {@code :(glob)} magic gives it the
     * same meaning: {@code *} and {@code ?} stay within a folder in both, and {@code **} agrees only as a whole segment
     * ({@code **}{@code /} for zero or more folders, a trailing {@code /**} for everything inside). An embedded
     * {@code **} ({@code src/**.java}) crosses folders in selection and not in git, so it is empty.
     */
    static Optional<String> translated(String glob) {
        if (glob == null) {
            return Optional.empty();
        }
        String normalized = normalize(glob);
        if (!SAFE.matcher(normalized).matches() || !WILDCARD.matcher(normalized).find()) {
            return Optional.empty();
        }
        for (String segment : normalized.split("/", -1)) {
            if (!equivalentSegment(segment)) {
                return Optional.empty();
            }
        }
        return Optional.of(normalized);
    }

    /** A whole {@code **}, or a segment with no {@code **} that git reads as selection does ({@code *}, {@code ?}). */
    private static boolean equivalentSegment(String segment) {
        if (segment.equals("**")) {
            return true;
        }
        return !segment.isEmpty() && !segment.contains("**") && !segment.equals(".") && !segment.equals("..");
    }

    /** As {@code RuleFileHeader.normalize}: trimmed, backslashes to slashes, no leading {@code ./} or {@code /}. */
    private static String normalize(String glob) {
        String g = glob.strip().replace('\\', '/');
        while (g.startsWith("./") || g.startsWith("/")) {
            g = g.substring(g.startsWith("./") ? 2 : 1);
        }
        return g;
    }
}
