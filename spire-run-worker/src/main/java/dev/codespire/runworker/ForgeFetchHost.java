package dev.codespire.runworker;

import dev.codespire.runtime.RunUnitSpec;
import java.net.URI;
import java.util.Set;

/**
 * The forge's host, the one host init may reach through a fetch proxy (M5). An arm with no fetch proxy ignores it.
 * A remote whose host is not a bare name keeps no fetch host: the arm that needs one refuses the unit by name, and
 * the arm that does not runs it as before.
 */
final class ForgeFetchHost {

    private ForgeFetchHost() {
    }

    static RunUnitSpec added(RunUnitSpec unit, String remoteUri) {
        try {
            String host = URI.create(remoteUri).getHost();
            return host == null ? unit : unit.withFetchHosts(Set.of(host));
        } catch (IllegalArgumentException notABareHost) {
            return unit;
        }
    }
}
