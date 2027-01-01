package dev.codespire.runtime.docker;

import dev.codespire.runtime.CheckProxyEnvironment;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.EnterpriseEnvironment;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * Where a check container sits. With no setting it stays on the default bridge with the deployment's whole
 * environment, as before the setting reached the checks. Closed is no network. Through a proxy it joins the
 * attempt's internal network alone, and the proxy forwards to a corporate upstream itself.
 *
 * @param networkMode null for the daemon's default
 */
record DockerCheckReach(String networkMode, Function<EnterpriseEnvironment, Map<String, String>> deployment) {
    static final DockerCheckReach AS_INSTALLED = new DockerCheckReach(null, EnterpriseEnvironment::environment);
    static final DockerCheckReach CLOSED = new DockerCheckReach("none", EnterpriseEnvironment::trustEnvironment);

    static DockerCheckReach through(String network) {
        return new DockerCheckReach(network, enterprise -> {
            Map<String, String> applied = new LinkedHashMap<>(enterprise.trustEnvironment());
            applied.putAll(CheckProxyEnvironment.of(EgressPolicy.PROXY_ALIAS, EgressPolicy.PROXY_PORT));
            return applied;
        });
    }
}
