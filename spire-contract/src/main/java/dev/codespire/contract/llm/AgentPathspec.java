package dev.codespire.contract.llm;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * A separate repository agent's diff slice on a harness (review agents, increment 3, Decision 4): its {@code paths}
 * globs as a git pathspec the prompt appends to the diff command. The prompt is the only channel to the agent's shell,
 * so a glob reaches it only when every character is plain; otherwise the agent reviews the whole diff. Pure.
 */
public final class AgentPathspec {

    /** The characters a glob may use to be passed to git: no quote, space, shell or pathspec magic. */
    private static final Pattern SAFE = Pattern.compile("[A-Za-z0-9._/*?-]+");

    private AgentPathspec() {
    }

    /**
     * {@code " -- ':(glob,icase)a' ':(glob,icase)b'"} for safe globs, {@code ""} for none, or empty when any glob is not
     * safe. Case is ignored, as {@code RepoAgent.matchesAny} ignores it when it selects the agent, so a change the
     * agent was chosen for is never left out of its diff.
     */
    public static Optional<String> of(List<String> globs) {
        if (globs == null || globs.isEmpty()) {
            return Optional.of("");
        }
        StringBuilder pathspec = new StringBuilder(" --");
        for (String glob : globs) {
            if (glob == null || !SAFE.matcher(glob).matches()) {
                return Optional.empty();
            }
            pathspec.append(" ':(glob,icase)").append(glob).append('\'');
        }
        return Optional.of(pathspec.toString());
    }
}
