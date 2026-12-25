package dev.codespire.orchestrator.work;

import dev.codespire.worksource.WorkSource;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * One tracker client per source for a listed page and its tickets. Building a client reads the project's own record to
 * check that the scope still names it, which cost one request per ticket before (artyomsv/code-spire#638). Each page
 * checks it again, because a name that a second project took over between two pages would list that project's tickets.
 */
final class WorkScanClients {
    private record Held(WorkSourceRegistry.Version version, UUID accountId, WorkSource client) {
        boolean serves(WorkSourceRegistry.Source source) {
            return version.equals(source.version()) && accountId.equals(source.accountId());
        }
    }

    private final Map<UUID, Held> held = new ConcurrentHashMap<>();

    boolean holds(WorkSourceRegistry.Source source) {
        Held current = held.get(source.id());
        return current != null && current.serves(source);
    }

    /** The page's client, built when there is none or when the source, its repository or its account changed. */
    WorkSource client(WorkSourceRegistry.Source source, Function<WorkSourceRegistry.Source, WorkSource> build) {
        Held current = held.get(source.id());
        if (current != null && current.serves(source)) return current.client();
        WorkSource built = build.apply(source);
        held.put(source.id(), new Held(source.version(), source.accountId(), built));
        return built;
    }

    /** Before a page is listed, and after a failure: the next read checks the scope again. */
    void drop(UUID source) { held.remove(source); }
}
