package dev.codespire.contract.review;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A repository agent: a {@code .codespire.d/*.md} file whose header says {@code kind: agent} (review agents, spec §1).
 * It is read from the target branch, like a rule file, and its body is a reviewer's instructions for one concern:
 *
 * <pre>
 * ---
 * kind: agent
 * name: migrations                  # [a-z0-9-], 1 to 32 characters, not a built-in agent's name
 * paths: ["**&#47;db/migration/**"]  # optional: run only when the change touches a match
 * run: separate                     # optional: separate | combined
 * model: strong                     # optional: strong | cheap
 * blocking: true                    # optional: its findings may be MAJOR; absent = at most MINOR
 * ---
 * You review database migrations. ...
 * </pre>
 *
 * <p>A file that cannot be read is never run as anything: {@code malformed} holds the one-line reason the review names.
 *
 * @param file the file's path in the repository
 */
public record RepoAgent(String file, String name, List<String> paths, String run, String model, boolean blocking,
                        String body, String malformed) {

    /** The built-in agents' names: the four locked lenses. A repository agent may not take one. */
    public static final Set<String> BUILT_IN = Set.of("security", "correctness", "rules", "tests");

    /** The longest body, in characters, after the header. */
    public static final int MAX_BODY_CHARS = 4_000;

    private static final Pattern NAME = Pattern.compile("[a-z0-9-]{1,32}");

    public RepoAgent {
        paths = paths == null ? List.of() : List.copyOf(paths);
    }

    /** The agent in {@code text}; {@link #malformed()} is set, with the first problem, when it cannot be run. */
    public static RepoAgent parse(String file, String text) {
        String[] lines = RuleFileHeader.headerLines(text);
        if (lines == null) {
            return refused(file, null, "it has no header closed by ---");
        }
        Keys keys = new Keys();
        for (String raw : lines) {
            String line = RuleFileHeader.withoutComment(raw).strip();
            if (line.isEmpty()) {
                continue;
            }
            int colon = line.indexOf(':');
            String problem = colon < 0 ? "a header line is not \"key: value\""
                    : keys.read(line.substring(0, colon).strip(), line.substring(colon + 1).strip());
            if (problem != null) {
                return refused(file, keys.name, problem);
            }
        }
        String body = RuleFileHeader.bodyAfterHeader(text).strip();
        String problem = keys.name == null ? "it has no name"
                : !"agent".equals(keys.kind) ? "its kind is not agent"
                : body.isEmpty() ? "it has no instructions after the header"
                : body.length() > MAX_BODY_CHARS ? "its instructions are over " + MAX_BODY_CHARS + " characters"
                : null;
        if (problem != null) {
            return refused(file, keys.name, problem);
        }
        return new RepoAgent(file, keys.name, keys.paths, keys.run, keys.model, keys.blocking, body, null);
    }

    /**
     * How this agent runs: its header's {@code run:} when it has one, else {@code depthDefault}, what the repository's
     * depth gives an agent that says nothing ({@link #run()} is null then).
     */
    public String runOr(String depthDefault) {
        return run == null ? depthDefault : run;
    }

    /** True when no {@code paths} were given, or any glob matches any of the changed paths. */
    public boolean matchesAny(Collection<String> changedPaths) {
        return new RuleFileHeader(paths, false, null).matchesAny(changedPaths);
    }

    private static RepoAgent refused(String file, String name, String reason) {
        return new RepoAgent(file, name, List.of(), null, "strong", false, "", reason);
    }

    /** The header keys as they are read; the first problem stops the read. */
    private static final class Keys {

        private String kind;
        private String name;
        private List<String> paths = List.of();
        private String run;
        private String model = "strong";
        private boolean blocking;

        /** Why one {@code key: value} line cannot be read, or null after it was read. */
        String read(String key, String rawValue) {
            String value = RuleFileHeader.unquoted(rawValue);
            return switch (key) {
                case "kind" -> {
                    kind = value.toLowerCase(java.util.Locale.ROOT);
                    yield null;
                }
                case "name" -> readName(value);
                case "paths" -> readPaths(rawValue);
                case "run" -> {
                    run = value;
                    yield notOneOf("run", value, List.of("separate", "combined"));
                }
                case "model" -> {
                    model = value;
                    yield notOneOf("model", value, List.of("strong", "cheap"));
                }
                case "blocking" -> {
                    blocking = value.equalsIgnoreCase("true");
                    yield notOneOf("blocking", value.toLowerCase(java.util.Locale.ROOT), List.of("true", "false"));
                }
                default -> "the header key \"" + key + "\" is unknown (kind, name, paths, run, model and blocking "
                        + "are read)";
            };
        }

        private String readName(String value) {
            if (!NAME.matcher(value).matches()) {
                return "name must be 1 to 32 characters of a-z, 0-9 and -";
            }
            if (BUILT_IN.contains(value)) {
                return "the name " + value + " belongs to a built-in agent";
            }
            name = value;
            return null;
        }

        private String readPaths(String rawValue) {
            List<String> globs = RuleFileHeader.quotedList(rawValue);
            if (globs == null) {
                return "paths must be a list of quoted globs, like [\"**/*.sql\"]";
            }
            for (String glob : globs) {
                try {
                    RuleFileHeader.glob(glob);
                } catch (IllegalArgumentException e) {
                    return "the paths glob \"" + glob + "\" is not supported: " + e.getMessage();
                }
            }
            paths = globs;
            return null;
        }

        /**
         * Why the value is not one of the allowed ones, or null when it is. A refused value stops the read, so the
         * field it was set to is never used.
         */
        private static String notOneOf(String key, String value, List<String> allowed) {
            return allowed.contains(value) ? null : key + " must be " + String.join(" or ", allowed);
        }
    }

    /** Never the body: it is the repository's content. */
    @Override
    public String toString() {
        return "RepoAgent[" + file + ", " + name + (malformed == null ? "" : ", malformed: " + malformed) + "]";
    }
}
