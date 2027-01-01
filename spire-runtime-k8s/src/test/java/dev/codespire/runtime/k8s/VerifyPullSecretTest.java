package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.runtime.CheckInternet;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.ImagePull;
import dev.codespire.runtime.RegistryCredential;
import dev.codespire.runtime.VerifyRun;
import dev.codespire.runtime.VerifyUnitSpec;
import io.fabric8.kubernetes.api.model.LocalObjectReference;
import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.api.model.PersistentVolumeClaim;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import io.fabric8.kubernetes.client.utils.Serialization;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The login for the images of the checks: who can see it, what a kubelet reads in it, and that it goes with the attempt. */
@EnableKubernetesMockClient(crud = true)
class VerifyPullSecretTest {
    private static final String RUN = VerifyMocks.RUN;
    private static final String SECRET = "TEST-pull-secret-value";
    private static final RegistryCredential LOGIN = login("registry.example.test:5000");
    private static final String DIGEST = "@sha256:" + "0".repeat(64);
    private static final VerifyUnitSpec SPEC =
            VerifyMocks.spec("TEST-one", "TEST-two").withPull(pull(LOGIN, "registry.example.test:5000/team/spire-check" + DIGEST));
    private static final String NAME = VerifyNames.pullSecret(RUN, VerifyMocks.ATTEMPT);
    private static final String PODS = "/api/v1/namespaces/" + VerifyMocks.NAMESPACE + "/pods";
    private static final UUID PERMIT = UUID.fromString("00000000-0000-4000-8000-000000000006");

    KubernetesClient client;
    KubernetesMockServer server;

    private HeldMocks held;
    private VerifyMocks verify;

    @BeforeEach
    void aParkedBuild() {
        held = new HeldMocks(client);
        held.seedParked(RUN);
        verify = new VerifyMocks(client, server);
    }

    private static RegistryCredential login(String registry) {
        return new RegistryCredential(registry, "TEST-user", SECRET);
    }

    private static ImagePull pull(RegistryCredential login, String... images) {
        return new ImagePull(login, Set.of(images));
    }

    private static List<String> pullSecretsOf(Pod pod) {
        return pod.getSpec().getImagePullSecrets().stream().map(LocalObjectReference::getName).toList();
    }

    private Secret pullSecret() {
        return client.secrets().inNamespace(VerifyMocks.NAMESPACE).withName(NAME).get();
    }

    private void remove() {
        assertTrue(verify.left().contains("Secret/" + NAME), "the case this test is for: " + verify.left());
        verify.units.runtime().removeVerify(MockUnits.handle(RUN), VerifyMocks.ATTEMPT);
        assertEquals(List.of(), verify.left());
    }

    private static JsonNode loginsIn(Secret secret) throws IOException {
        byte[] file = Base64.getDecoder().decode(secret.getData().get(PullSecret.FILE));
        return new ObjectMapper().readTree(file).get("auths");
    }

    private static List<String> namesFor(String registry, String... images) throws IOException {
        VerifyUnit unit = VerifyMocks.unit(SPEC.withPull(pull(login(registry), images)));
        return namesIn(loginsIn(PullSecret.of(unit, VerifyMocks.PULL.claim())));
    }

    /**
     * The rule of the kubelet, in short, for names without a wildcard: {@code Add}, {@code URLsMatch} and {@code Lookup} in
     * pkg/credentialprovider/keyring.go.
     *
     * @param repository as the kubelet reads it from the image, with no tag and no digest
     */
    private static boolean isOfferedFor(String repository, List<String> names) {
        List<String> keys = names.stream().map(name -> name.replaceFirst("^https://", "").replaceFirst("^([^/]+)/v[12]/", "$1/"))
                .map(name -> name.replaceFirst("/$", "")).toList();
        String host = repository.substring(0, repository.indexOf('/'));
        boolean isNamed = keys.stream().anyMatch(key -> repository.startsWith(key) && (key.equals(host) || key.startsWith(host + "/")));
        return isNamed || host.equals("docker.io") && keys.contains("index.docker.io");
    }

    private static List<String> namesIn(JsonNode logins) {
        List<String> names = new ArrayList<>();
        logins.fieldNames().forEachRemaining(names::add);
        return names;
    }

    @Test
    void theChecksPodNamesThePullSecretAndNoContainerMountsIt() {
        Pod checks = new VerifyPods(held.disk()).checks(VerifyMocks.unit(SPEC), 60);

        assertEquals(List.of(NAME), pullSecretsOf(checks));
        Pod containersSee = new PodBuilder(checks).editSpec().withImagePullSecrets(List.of()).endSpec().build();
        String seen = Serialization.asJson(containersSee);
        assertFalse(seen.contains(NAME), seen);
        assertFalse(seen.contains(SECRET), seen);
        assertFalse(seen.contains("TEST-user"), seen);
    }

    @Test
    void thePreparePodAndTheProxyPodDoNotNameIt() {
        CheckInternet open = CheckInternet.through(new EgressPolicy(EgressPolicy.Mode.REPORT, Set.of()));
        VerifyUnit unit = VerifyMocks.unit(SPEC.withInternet(open));

        assertEquals(List.of(), pullSecretsOf(new VerifyPods(held.disk()).prepare(unit, 60)));
        assertEquals(List.of(), pullSecretsOf(VerifyPods.web(unit, 60)));
    }

    /** The API server adds the account's Secrets to a pod that names none, and the prepare pod is one. */
    @Test
    void theChecksPodKeepsThePullSecretsOfItsServiceAccount() {
        Pod prepare = new PodBuilder(new VerifyPods(held.disk()).prepare(VerifyMocks.unit(SPEC), 60)).editSpec()
                .addNewImagePullSecret("TEST-of-the-account").endSpec().build();
        server.expect().post().withPath(PODS).andReturn(HttpURLConnection.HTTP_CREATED, prepare).once();
        Pod ended = new PodBuilder(prepare).withNewStatus().withPhase("Succeeded")
                .withInitContainerStatuses(MockUnits.ended(PodSupport.SEAL, 0))
                .withContainerStatuses(MockUnits.ended(VerifyNames.PREPARE, 0)).endStatus().build();
        server.expect().get().withPath(PODS + "/" + VerifyMocks.preparePod()).andReturn(HttpURLConnection.HTTP_OK, ended).always();
        verify.preparePrints("{\"event\":\"prepared\",\"head\":\"" + VerifyMocks.HEAD + "\"}\n");

        CompletableFuture<VerifyRun> verifying = verify.verifying(SPEC, () -> true);
        verify.units.awaitPod(VerifyMocks.checksPod());

        assertEquals(Set.of("TEST-of-the-account", NAME), Set.copyOf(pullSecretsOf(verify.pod(VerifyMocks.checksPod()))));
        verify.checksAre(VerifyMocks.Phase.SUCCEEDED, VerifyMocks.exited(0, 0), VerifyMocks.exited(1, 0));
        VerifyMocks.resultOf(verifying);
    }

    /** An older worker that takes the attempt over deletes the claim, and it does not know the Secret. */
    @Test
    void theOwnerOfTheLoginIsTheClaimOfTheAttemptAlone() {
        CompletableFuture<VerifyRun> verifying = verify.verifying(SPEC, () -> true);
        verify.prepares(VerifyMocks.HEAD);
        verify.units.awaitPod(VerifyMocks.checksPod());

        PersistentVolumeClaim claim = client.persistentVolumeClaims().inNamespace(VerifyMocks.NAMESPACE)
                .withName(VerifyNames.claim(RUN, VerifyMocks.ATTEMPT)).get();
        List<OwnerReference> owners = pullSecret().getMetadata().getOwnerReferences();
        assertEquals(List.of("PersistentVolumeClaim/" + claim.getMetadata().getName()),
                owners.stream().map(owner -> owner.getKind() + "/" + owner.getName()).toList());
        assertNotNull(claim.getMetadata().getUid(), "the case this test is for");
        assertEquals(claim.getMetadata().getUid(), owners.getFirst().getUid());
        verify.checksAre(VerifyMocks.Phase.SUCCEEDED, VerifyMocks.exited(0, 0), VerifyMocks.exited(1, 0));
        VerifyMocks.resultOf(verifying);
    }

    /** A pod that names a pull Secret does not get those of its service account, so none is named without a login. */
    @Test
    void aVerifyWithNoLoginOfItsOwnHasNoPullSecret() {
        CompletableFuture<VerifyRun> verifying = verify.verifying(VerifyMocks.spec("TEST-one"), () -> true);
        verify.prepares(VerifyMocks.HEAD);
        verify.units.awaitPod(VerifyMocks.checksPod());

        assertEquals(List.of(), pullSecretsOf(verify.pod(VerifyMocks.checksPod())));
        assertNull(pullSecret());
        verify.checksAre(VerifyMocks.Phase.SUCCEEDED, VerifyMocks.exited(0, 0));
        VerifyMocks.resultOf(verifying);
    }

    @Test
    void theKubeletFindsTheLoginByTheRepositoryOfTheImage() throws IOException {
        Secret secret = PullSecret.of(VerifyMocks.unit(SPEC), VerifyMocks.PULL.claim());

        assertEquals("kubernetes.io/dockerconfigjson", secret.getType());
        assertEquals(List.of(".dockerconfigjson"), List.copyOf(secret.getData().keySet()));
        assertTrue(secret.getImmutable(), "nobody may change the login of an attempt that runs");
        assertEquals(List.of("registry.example.test:5000/team/spire-check"), namesIn(loginsIn(secret)));
        JsonNode login = loginsIn(secret).get("registry.example.test:5000/team/spire-check");
        assertEquals("TEST-user", login.get("username").asText());
        assertEquals(SECRET, login.get("password").asText());
        assertEquals("TEST-user:" + SECRET,
                new String(Base64.getDecoder().decode(login.get("auth").asText()), StandardCharsets.UTF_8));
    }

    /** The pod has the agent image and the publisher image too, and the saved account may have no right to read them. */
    @Test
    void theLoginIsNotOfferedForAnotherImageOnTheSameHost() throws IOException {
        for (String host : List.of("registry.example.test", "registry.example.test:5000", "docker.io", "registry-1.docker.io")) {
            List<String> names = namesFor(host, host + "/team/spire-check" + DIGEST);

            assertTrue(isOfferedFor(host + "/team/spire-check", names), host);
            assertFalse(isOfferedFor(host + "/team/spire-agent-codex", names), host);
            assertFalse(isOfferedFor(host + "/other/spire-publisher", names), host);
        }
    }

    @Test
    void theOldHostOfDockerHubIsNamedAsTheKubeletReadsIt() throws IOException {
        assertEquals(List.of("docker.io/team/spire-check"), namesFor("index.docker.io", "index.docker.io/team/spire-check" + DIGEST));
    }

    /** The kubelet drops the first v1 or v2 of a name, so one that belongs to the path is there two times. */
    @Test
    void aPathThatBeginsLikeAnApiVersionIsFound() throws IOException {
        List<String> names = namesFor("registry.example.test", "registry.example.test/v1/team/spire-check" + DIGEST);

        assertTrue(isOfferedFor("registry.example.test/v1/team/spire-check", names), names.toString());
        assertFalse(isOfferedFor("registry.example.test/v1/team/spire-agent-codex", names), names.toString());
    }

    @Test
    void eachRepositoryHasOneNameWithoutTagAndDigest() throws IOException {
        assertEquals(List.of("registry.example.test:5000/a", "registry.example.test:5000/b"), namesFor("registry.example.test:5000",
                "registry.example.test:5000/a:TEST", "registry.example.test:5000/a" + DIGEST, "registry.example.test:5000/b:TEST" + DIGEST));
    }

    @Test
    void theLoginIsMadeAfterThePrepareCredentialIsGone() {
        CompletableFuture<VerifyRun> verifying = verify.verifying(SPEC, () -> true);
        verify.units.awaitPod(VerifyMocks.preparePod());
        assertNull(pullSecret(), "nothing pulls with it yet");
        verify.prepares(VerifyMocks.HEAD);

        verify.units.awaitPod(VerifyMocks.checksPod());

        assertNotNull(pullSecret(), "the kubelet has no login for the images");
        assertNull(verify.secret(), "the credential that can push is beside the agent's code");
        verify.checksAre(VerifyMocks.Phase.SUCCEEDED, VerifyMocks.exited(0, 0), VerifyMocks.exited(1, 0));
        VerifyMocks.resultOf(verifying);
    }

    @Test
    void thePullSecretGoesWithTheAttempt() {
        assertTrue(VerifySecrets.of(RUN, VerifyNames.attempt(VerifyMocks.ATTEMPT)).contains(NAME));
        CompletableFuture<VerifyRun> verifying = verify.verifying(SPEC, () -> true);
        verify.prepares(VerifyMocks.HEAD);
        verify.checksAre(VerifyMocks.Phase.SUCCEEDED, VerifyMocks.exited(0, 0), VerifyMocks.exited(1, 0));
        VerifyMocks.resultOf(verifying);

        remove();
    }

    private VerifyWait.Bounds minute() {
        return new VerifyWait.Bounds(System.nanoTime() + Duration.ofMinutes(1).toNanos(), () -> true);
    }

    private VerifyReport.Checks checksWithin(VerifyWait.Bounds bounds) {
        KubernetesRuntimeConfig config = MockUnits.shortConfig();
        return new VerifyChecks(client, new VerifyPods(held.disk()), new VerifyWait(client, config))
                .run(VerifyMocks.unit(SPEC), VerifyMocks.PULL, bounds);
    }

    @Test
    void itGoesAfterAStop() {
        assertEquals(List.of(), exitsOfStarted(checksWithin(new VerifyWait.Bounds(minute().deadline(), () -> false))));

        remove();
    }

    private static List<Integer> exitsOfStarted(VerifyReport.Checks checks) {
        return checks.checks().stream().map(VerifyRun.Check::exitCode).filter(Objects::nonNull).toList();
    }

    @Test
    void itGoesWhenThePodCouldNotBeCreated() {
        server.expect().post().withPath(PODS)
                .andReturn(HttpURLConnection.HTTP_FORBIDDEN, new StatusBuilder().withCode(HttpURLConnection.HTTP_FORBIDDEN)
                        .withReason("Forbidden").withMessage("TEST not allowed").build()).always();

        assertEquals(List.of(VerifyChecks.NEVER_RAN), checksWithin(minute()).checks());

        assertNull(verify.pod(VerifyMocks.checksPod()));
        // The attempt's claim is made in a step before this one, and a removal by attempt does not need it.
        remove();
    }

    private void seedWhatADeadWorkerLeft() {
        verify.seedAttempt(SPEC);
        client.secrets().inNamespace(VerifyMocks.NAMESPACE).resource(PullSecret.of(VerifyMocks.unit(SPEC), VerifyMocks.PULL.claim())).create();
    }

    @Test
    void itGoesWithTheAttemptOfAWorkerThatDied() {
        seedWhatADeadWorkerLeft();

        remove();
    }

    @Test
    void aPermitRemovesIt() throws Exception {
        seedWhatADeadWorkerLeft();
        CompletableFuture<Finalization> publishing = CompletableFuture.supplyAsync(() -> verify.units.runtime().publishHeld(
                MockUnits.handle(RUN), HeldMocks.BINDING, PERMIT, TestUnits.permitted(RUN), line -> { }, () -> true));
        verify.units.awaitPod(UnitNames.publisherPod(RUN));
        assertNull(pullSecret(), "the login outlived the checks");
        verify.units.setStatus(UnitNames.publisherPod(RUN), new MockUnits.Status("Succeeded", null,
                List.of(MockUnits.ended(PodSupport.SEAL, 0)), List.of(MockUnits.ended(PublisherPod.PUBLISHER, 0))));
        assertNotNull(publishing.get(60, TimeUnit.SECONDS));
    }

    @Test
    void aParkRemovesIt() {
        seedWhatADeadWorkerLeft();

        verify.units.runtime().park(MockUnits.handle(RUN));

        assertNull(pullSecret());
    }
}
