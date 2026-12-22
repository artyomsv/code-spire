package dev.codespire.runtime.docker;

import com.github.dockerjava.api.DockerClient;
import dev.codespire.runtime.EgressAttempt;
import dev.codespire.runtime.ModelProxyReport;
import dev.codespire.runtime.ProxyLogParser;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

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
     * Empty for a unit with no proxy.
     */
    List<EgressAttempt> egressOf(String runId) {
        List<EgressAttempt> seen = new ArrayList<>(recordOf(runId, DockerRunNetworks.PROXY));
        webOf(runId).forEach(attempt -> seen.add(attempt.from(EgressAttempt.Source.WEB)));
        return List.copyOf(seen);
    }

    /** A web log that cannot be read costs its own sites only: the model's record decides a failure's cause. */
    private List<EgressAttempt> webOf(String runId) {
        try {
            return recordOf(runId, DockerRunNetworks.WEB);
        } catch (RuntimeException unread) {
            LOG.log(System.Logger.Level.WARNING, "run " + runId + ": the web proxy's log could not be read ("
                    + unread.getClass().getSimpleName() + "); the sites its agent opened are not recorded");
            return List.of();
        }
    }

    private List<EgressAttempt> recordOf(String runId, String role) {
        var proxy = client.listContainersCmd().withShowAll(true)
                .withLabelFilter(Map.of(DockerRunRuntime.RUN_ID_LABEL, runId, DockerRunRuntime.ROLE_LABEL, role))
                .exec();
        if (proxy.isEmpty()) {
            return List.of();
        }
        return ProxyLogParser.parse(proxies.logOf(proxy.getFirst().getId()));
    }

    /** What the unit's model proxy saw, read once and never followed. {@link ModelProxyReport#NONE} without one. */
    ModelProxyReport modelProxyOf(String runId) {
        var proxy = client.listContainersCmd().withShowAll(true)
                .withLabelFilter(Map.of(DockerRunRuntime.RUN_ID_LABEL, runId,
                        DockerRunRuntime.ROLE_LABEL, ModelProxyContainer.ROLE))
                .exec();
        if (proxy.isEmpty()) {
            return ModelProxyReport.NONE;
        }
        return modelProxies.reportOf(proxy.getFirst().getId());
    }
}
