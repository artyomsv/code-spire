package dev.codespire.runtime.k8s;

import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.StoreLink;
import dev.codespire.runtime.TinyproxyConfig;
import io.fabric8.kubernetes.api.model.ObjectMeta;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The Secrets of one unit: one per container's environment, so no container can read another's values, plus one
 * for the inputs. Every Secret is immutable and owned by the unit's anchor, so deleting the anchor deletes them.
 */
final class UnitSecrets {

    static final String SECRET_ROLE = "secret";
    static final String EGRESS_CONF = "SPIRE_EGRESS_CONF";
    static final String EGRESS_FILTER = "SPIRE_EGRESS_FILTER";
    /** The egress proxy takes its one client, the model proxy in its own pod, over loopback. */
    static final String LOOPBACK = "127.0.0.1";

    private UnitSecrets() {
    }

    static List<Secret> of(RunUnitSpec spec, KubernetesRuntimeConfig config, OwnerReference anchor) {
        String runId = spec.runId();
        UnitContext unit = new UnitContext(spec, config, anchor);
        List<Secret> secrets = new ArrayList<>();
        secrets.add(secret(unit, UnitNames.environmentSecret(runId, "fetch"),
                spec.environmentBehindFetch(spec.init())));
        secrets.add(secret(unit, UnitNames.environmentSecret(runId, "agent"),
                GitSafeDirectories.addedTo(spec.environmentFor(spec.agent()), spec)));
        // A publisher that pushes, or gates a held build, holds the write credential, which must not be in the cluster
        // while the agent runs.
        if (!UnitRefusals.writesToTheClaim(spec)) {
            secrets.add(publisher(unit));
        }
        secrets.add(secret(unit, UnitNames.environmentSecret(runId, "model"),
                spec.environmentFor(spec.modelProxy())));

        // A proxied unit always enforces, whatever mode the spec carries.
        EgressPolicy own = new EgressPolicy(EgressPolicy.Mode.ENFORCE, spec.egress().hosts());
        secrets.add(secret(unit, UnitNames.environmentSecret(runId, "egress"),
                proxyEnvironment(own, spec.enterprise(), new TinyproxyConfig.Listener(EgressPolicy.PROXY_PORT, LOOPBACK))));
        secrets.add(secret(unit, UnitNames.environmentSecret(runId, "fetchproxy"), fetchProxyEnvironment(spec)));

        if (spec.web() != null) {
            secrets.add(secret(unit, UnitNames.environmentSecret(runId, UnitNames.WEB_SECRET),
                    proxyEnvironment(spec.web(), spec.enterprise(), WEB_LISTENER)));
        }

        Map<String, String> files = spec.inputs() == null ? Map.of() : spec.inputs().files();
        secrets.add(secret(unit, UnitNames.inputsSecret(runId), files));
        return List.copyOf(secrets);
    }

    /** Only this proxy knows the build store, and it is closed before the agent starts. */
    private static Map<String, String> fetchProxyEnvironment(RunUnitSpec spec) {
        EgressPolicy fetch = new EgressPolicy(EgressPolicy.Mode.ENFORCE, spec.fetchHosts());
        Map<String, String> environment = proxyEnvironment(fetch, spec.enterprise(),
                new TinyproxyConfig.Listener(RunUnitSpec.FETCH_PROXY_PORT, null));
        StoreLink.of(spec.init()).ifPresent(link ->
                environment.computeIfPresent(EGRESS_CONF, (name, config) -> TinyproxyConfig.withStore(config, link)));
        return environment;
    }

    static Secret publisher(UnitContext unit) {
        return publisher(unit, Map.of());
    }

    /**
     * The publisher's environment; for one that pushes it is created with its own pod ({@link PublishStep}).
     *
     * @param late what only this one pod gets, and what is in no stored unit: a gate's link to the build store
     */
    static Secret publisher(UnitContext unit, Map<String, String> late) {
        Map<String, String> environment = new LinkedHashMap<>(unit.spec().environmentFor(unit.spec().publisher()));
        environment.putAll(late);
        return secret(unit, UnitNames.environmentSecret(unit.runId(), "publisher"), environment);
    }

    /** A web proxy listens on every address of its pod: its policy says who may ask. */
    static final TinyproxyConfig.Listener WEB_LISTENER =
            new TinyproxyConfig.Listener(RunUnitSpec.WEB_PROXY_PORT, null);

    /** The whole environment of one proxy container: its configuration and its filter. */
    static Map<String, String> proxyEnvironment(EgressPolicy policy, EnterpriseEnvironment enterprise,
                                                TinyproxyConfig.Listener listener) {
        Map<String, String> environment = new LinkedHashMap<>();
        environment.put(EGRESS_CONF, TinyproxyConfig.configFor(policy, enterprise, listener));
        environment.put(EGRESS_FILTER, TinyproxyConfig.filterFor(policy));
        return environment;
    }

    private static Secret secret(UnitContext unit, String name, Map<String, String> entries) {
        return environment(new ObjectMetaBuilder()
                .withName(name)
                .withNamespace(unit.namespace())
                .withLabels(UnitNames.labels(unit.runId(), SECRET_ROLE))
                .withOwnerReferences(unit.anchor())
                .build(), entries);
    }

    /** An immutable Secret that is one container's whole environment. */
    static Secret environment(ObjectMeta metadata, Map<String, String> entries) {
        Map<String, String> data = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : entries.entrySet()) {
            data.put(entry.getKey(),
                    Base64.getEncoder().encodeToString(entry.getValue().getBytes(StandardCharsets.UTF_8)));
        }
        return new SecretBuilder()
                .withMetadata(metadata)
                .withType("Opaque")
                .withImmutable(true)
                .withData(data)
                .build();
    }
}
