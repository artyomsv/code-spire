package dev.codespire.runtime.docker;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.model.Container;
import dev.codespire.runtime.EgressAttempt;
import dev.codespire.runtime.ModelProxyReport;
import dev.codespire.runtime.ProxyLogParser;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** What a unit's proxies saw, read from their logs after the agent has gone. Each proxy is found by its role label. */
final class ProxyRecords {

    private static final System.Logger LOG = System.getLogger(ProxyRecords.class.getName());

    private final DockerClient client;

    private final EgressProxyContainer proxies;

    private final ModelProxyContainer modelProxies;

    ProxyRecords(DockerClient client, EgressProxyContainer proxies, ModelProxyContainer modelProxies) {
        this.client = client;
        this.proxies = proxies;
        this.modelProxies = modelProxies;
    }

    /**
     * What the unit's proxy saw, then what its web proxy saw, read once and never followed, after the agent has gone.
     * Empty for a unit with no proxy. A log that cannot be read costs its own hosts only, never the other proxy's.
     */
    List<EgressAttempt> egressOf(String runId) {
        List<EgressAttempt> seen = new ArrayList<>(recordOf(runId, DockerRunNetworks.PROXY));
        recordOf(runId, DockerRunNetworks.WEB).forEach(attempt -> seen.add(attempt.from(EgressAttempt.Source.WEB)));
        return List.copyOf(seen);
    }

    private List<EgressAttempt> recordOf(String runId, String role) {
        try {
            return containerOf(runId, role).map(proxies::logOf).map(ProxyLogParser::parse).orElse(List.of());
        } catch (RuntimeException unread) {
            LOG.log(System.Logger.Level.WARNING, "run " + runId + ": the log of its " + role
                    + " container could not be read; the hosts it saw are not recorded", withoutItsMessage(unread));
            return List.of();
        }
    }

    /** The failure's type and stack. Its message is dropped: it can hold the daemon's response, so text of the unit. */
    private static RuntimeException withoutItsMessage(RuntimeException failure) {
        RuntimeException named = new RuntimeException(failure.getClass().getName());
        named.setStackTrace(failure.getStackTrace());
        return named;
    }

    /** What the unit's model proxy saw, read once and never followed. {@link ModelProxyReport#NONE} without one. */
    ModelProxyReport modelProxyOf(String runId) {
        return containerOf(runId, ModelProxyContainer.ROLE).map(modelProxies::reportOf).orElse(ModelProxyReport.NONE);
    }

    /** The id of the run's container with this role, stopped or not. Empty when the unit has none. */
    private Optional<String> containerOf(String runId, String role) {
        return client.listContainersCmd().withShowAll(true)
                .withLabelFilter(Map.of(DockerRunRuntime.RUN_ID_LABEL, runId, DockerRunRuntime.ROLE_LABEL, role))
                .exec().stream().map(Container::getId).findFirst();
    }
}
