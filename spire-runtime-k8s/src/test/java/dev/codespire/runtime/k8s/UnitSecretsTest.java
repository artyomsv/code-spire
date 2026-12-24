package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.TinyproxyConfig;
import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.api.model.OwnerReferenceBuilder;
import io.fabric8.kubernetes.api.model.Secret;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class UnitSecretsTest {

    private static final String RUN = UnitNamesTest.RUN;
    private static final String FETCH_TOKEN = "TEST-token";
    private static final String MODEL_SECRET = "TEST-model-secret";
    private static final String PLACEHOLDER = "TEST-placeholder";

    private static final KubernetesRuntimeConfig CONFIG = new KubernetesRuntimeConfig("test-ns",
            "TEST-publisher:TEST", "TEST-egress:TEST", List.of("192.0.2.10:9999"), "192.0.2.20:443", "192.0.2.53:53",
            "kube-system", Map.of("k8s-app", "kube-dns"), List.of(), List.of(), 3, Duration.ofSeconds(5),
            Duration.ofSeconds(30), Duration.ofSeconds(60), Duration.ofSeconds(60), "100m", "128Mi",
            KubernetesRuntimeConfig.NodeCanary.KUBELET);

    private static final OwnerReference ANCHOR = new OwnerReferenceBuilder()
            .withApiVersion("v1").withKind("ConfigMap").withName(UnitNames.anchor(RUN)).withUid("TEST-uid").build();

    private static RunUnitSpec spec() {
        RunUnitSpec base = TestUnits.proxiedReview(RUN);
        ContainerSpec init = new ContainerSpec(base.init().image(), base.init().argv(),
                Map.of("TEST_TOKEN", FETCH_TOKEN), base.init().mounts());
        ContainerSpec agent = new ContainerSpec(base.agent().image(), base.agent().argv(),
                Map.of("TEST_API_KEY", PLACEHOLDER), base.agent().mounts());
        ContainerSpec model = new ContainerSpec(base.modelProxy().image(), base.modelProxy().argv(),
                Map.of("TEST_REAL_KEY", MODEL_SECRET), base.modelProxy().mounts());
        return base.withInit(init).withAgent(agent).withModelProxy(model);
    }

    private static Secret named(List<Secret> secrets, String name) {
        return secrets.stream().filter(secret -> secret.getMetadata().getName().equals(name)).findFirst()
                .orElseThrow(() -> new AssertionError("no Secret " + name));
    }

    private static List<String> names(List<Secret> secrets) {
        return secrets.stream().map(secret -> secret.getMetadata().getName()).toList();
    }

    private static String value(Secret secret, String key) {
        String encoded = secret.getData().get(key);
        return encoded == null ? null : new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
    }

    private static String everything(Secret secret) {
        StringBuilder text = new StringBuilder();
        secret.getData().values().forEach(encoded ->
                text.append(new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8)).append('\n'));
        return text.toString();
    }

    @Test
    void everyContainerGetsItsOwnSecretAndNoValueAppearsTwice() {
        List<Secret> secrets = UnitSecrets.of(spec(), CONFIG, ANCHOR);
        // Each credential is where it belongs, so the loop below is not over an empty or partial list.
        assertEquals(UnitNames.secretNames(RUN), names(secrets));
        assertEquals(FETCH_TOKEN, value(named(secrets, UnitNames.environmentSecret(RUN, "fetch")), "TEST_TOKEN"));
        assertEquals(MODEL_SECRET, value(named(secrets, UnitNames.environmentSecret(RUN, "model")), "TEST_REAL_KEY"));
        for (Secret secret : secrets) {
            String name = secret.getMetadata().getName();
            assertEquals(name.equals(UnitNames.environmentSecret(RUN, "fetch")),
                    everything(secret).contains(FETCH_TOKEN), name);
            assertEquals(name.equals(UnitNames.environmentSecret(RUN, "model")),
                    everything(secret).contains(MODEL_SECRET), name);
        }
    }

    @Test
    void theAgentsSecretHoldsThePlaceholderNeverTheRealCredential() {
        Secret agent = named(UnitSecrets.of(spec(), CONFIG, ANCHOR), UnitNames.environmentSecret(RUN, "agent"));
        assertEquals(PLACEHOLDER, value(agent, "TEST_API_KEY"));
        assertFalse(everything(agent).contains(MODEL_SECRET));
        assertNull(agent.getData().get("TEST_REAL_KEY"));
    }

    /**
     * An emptyDir is root's and the agent is 1001, so git refused the clone as dubious ownership: the agent trusts
     * the work tree init wrote, and not the inputs, which init also mounts writable.
     */
    @Test
    void theAgentTrustsTheWorkTreeInitClonedAndNothingElse() {
        List<Secret> secrets = UnitSecrets.of(spec(), CONFIG, ANCHOR);
        Secret agent = named(secrets, UnitNames.environmentSecret(RUN, "agent"));
        assertEquals("1", value(agent, GitSafeDirectories.COUNT));
        assertEquals("safe.directory", value(agent, GitSafeDirectories.KEY_PREFIX + 0));
        assertEquals("/work", value(agent, GitSafeDirectories.VALUE_PREFIX + 0));
        assertEquals(PLACEHOLDER, value(agent, "TEST_API_KEY"));
        for (Secret secret : secrets) {
            if (secret != agent) {
                assertNull(secret.getData().get(GitSafeDirectories.COUNT), secret.getMetadata().getName());
            }
        }
    }

    /** An agent that sets its own git config keeps it: a second count would renumber its entries. */
    @Test
    void anAgentThatSetsItsOwnGitConfigIsLeftAlone() {
        RunUnitSpec base = spec();
        ContainerSpec own = new ContainerSpec(base.agent().image(), base.agent().argv(),
                Map.of("GIT_CONFIG_COUNT", "1", "GIT_CONFIG_KEY_0", "TEST.key", "GIT_CONFIG_VALUE_0", "TEST-value"),
                base.agent().mounts());
        Secret agent = named(UnitSecrets.of(base.withAgent(own), CONFIG, ANCHOR),
                UnitNames.environmentSecret(RUN, "agent"));
        assertEquals("TEST-value", value(agent, "GIT_CONFIG_VALUE_0"));
        assertEquals(3, agent.getData().size());
    }

    @Test
    void theInputsSecretHoldsEachFileByteForByte() {
        RunUnitSpec spec = TestUnits.inputsOfTwoHundredTwentyFourKibibytes(RUN);
        Secret inputs = named(UnitSecrets.of(spec, CONFIG, ANCHOR), UnitNames.inputsSecret(RUN));
        assertEquals(spec.inputs().files().size(), inputs.getData().size());
        for (Map.Entry<String, String> file : spec.inputs().files().entrySet()) {
            assertEquals(file.getValue(), value(inputs, file.getKey()));
        }
    }

    @Test
    void aUnitWithoutInputsStillGetsAnEmptyInputsSecret() {
        Secret inputs = named(UnitSecrets.of(TestUnits.withoutInputs(RUN), CONFIG, ANCHOR), UnitNames.inputsSecret(RUN));

        assertTrue(inputs.getData().isEmpty());
    }

    @Test
    void aReviewWithNoInputFilesStillGetsAnEmptyInputsSecret() {
        RunUnitSpec spec = spec().withInputs(new dev.codespire.runtime.UnitInputs(
                TestUnits.INPUTS_VOLUME, TestUnits.INPUTS_PATH, Map.of()));
        Secret inputs = named(UnitSecrets.of(spec, CONFIG, ANCHOR), UnitNames.inputsSecret(RUN));
        assertTrue(inputs.getData().isEmpty());
    }

    @Test
    void theEgressProxyAcceptsLoopbackOnlyAndTheFetchProxyAllowsTheForgeHostAlone() {
        RunUnitSpec spec = spec();
        List<Secret> secrets = UnitSecrets.of(spec, CONFIG, ANCHOR);
        Secret egress = named(secrets, UnitNames.environmentSecret(RUN, "egress"));
        Secret fetch = named(secrets, UnitNames.environmentSecret(RUN, "fetchproxy"));

        String egressConf = value(egress, "SPIRE_EGRESS_CONF");
        assertTrue(egressConf.contains("Port 8888"));
        assertTrue(egressConf.contains("Allow 127.0.0.1"));
        assertEquals(TinyproxyConfig.filterFor(new EgressPolicy(EgressPolicy.Mode.ENFORCE, spec.egress().hosts())),
                value(egress, "SPIRE_EGRESS_FILTER"));

        String fetchConf = value(fetch, "SPIRE_EGRESS_CONF");
        assertTrue(fetchConf.contains("Port 8889"));
        assertFalse(fetchConf.contains("Allow"));
        assertEquals(TinyproxyConfig.filterFor(new EgressPolicy(EgressPolicy.Mode.ENFORCE, spec.fetchHosts())),
                value(fetch, "SPIRE_EGRESS_FILTER"));
    }

    /** The store's port and host are for the clone alone: the agent talks to the other two proxies. */
    @Test
    void onlyTheFetchProxyOfThisUnitKnowsTheBuildStore() {
        RunUnitSpec stored = StoredUnits.continued(RUN, StoredUnits.link(StoredUnits.PLAIN_LINK, StoredUnits.ADDRESS));
        java.util.TreeSet<String> hosts = new java.util.TreeSet<>(stored.fetchHosts());
        hosts.add(StoredUnits.ADDRESS);
        stored = stored.withFetchHosts(hosts)
                .withWeb(new EgressPolicy(EgressPolicy.Mode.ENFORCE, Set.of("web.example.test")));

        int proxies = 0;
        for (Secret secret : UnitSecrets.of(stored, CONFIG, ANCHOR)) {
            String conf = value(secret, "SPIRE_EGRESS_CONF");
            if (conf == null) {
                continue;
            }
            proxies++;
            boolean isFetch = secret.getMetadata().getName().equals(UnitNames.environmentSecret(RUN, "fetchproxy"));
            assertEquals(isFetch, conf.contains("ConnectPort 9000"), secret.getMetadata().getName());
            assertEquals(isFetch, value(secret, "SPIRE_EGRESS_FILTER").contains("^10\\.0\\.0\\.5$"),
                    secret.getMetadata().getName());
            assertFalse(everything(secret).contains("X-Amz-"), secret.getMetadata().getName());
        }
        assertEquals(3, proxies);
        Secret other = named(UnitSecrets.of(TestUnits.held(RUN), CONFIG, ANCHOR), UnitNames.environmentSecret(RUN, "fetchproxy"));
        assertFalse(value(other, "SPIRE_EGRESS_CONF").contains("ConnectPort 9000"));
    }

    @Test
    void aProxiedUnitAlwaysEnforcesWhateverModeTheSpecCarries() {
        RunUnitSpec report = TestUnits.proxiedReview(RUN);
        RunUnitSpec reporting = new RunUnitSpec(RUN, report.init(), report.agent(), report.publisher(),
                report.enterprise(), new EgressPolicy(EgressPolicy.Mode.REPORT, report.egress().hosts()),
                1L << 30, 1_000_000_000L, 1L << 30, Duration.ofMinutes(10))
                .withModelProxy(report.modelProxy()).withInputs(report.inputs()).withFetchHosts(report.fetchHosts());
        Secret egress = named(UnitSecrets.of(reporting, CONFIG, ANCHOR), UnitNames.environmentSecret(RUN, "egress"));
        assertTrue(value(egress, "SPIRE_EGRESS_CONF").contains("FilterDefaultDeny Yes"));
    }

    @Test
    void everySecretIsOwnedByTheAnchorAndCarriesTheUnitLabel() {
        List<Secret> secrets = UnitSecrets.of(spec(), CONFIG, ANCHOR);
        assertEquals(UnitNames.secretNames(RUN), names(secrets));
        for (Secret secret : secrets) {
            assertEquals(List.of(ANCHOR), secret.getMetadata().getOwnerReferences());
            assertEquals(UnitNames.digest(RUN), secret.getMetadata().getLabels().get(UnitNames.UNIT_LABEL));
            assertEquals("Opaque", secret.getType());
            assertTrue(secret.getImmutable());
        }
    }

    @Test
    void namesComeFromUnitNames() {
        Set<String> produced = new HashSet<>();
        UnitSecrets.of(spec(), CONFIG, ANCHOR).forEach(secret -> produced.add(secret.getMetadata().getName()));
        assertEquals(new HashSet<>(UnitNames.secretNames(RUN)), produced);
    }
}
