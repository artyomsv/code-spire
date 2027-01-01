package dev.codespire.imagestore;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Rules that hold for each single request. {@link ImageLoginTest} shows them in a whole copy. */
class RegistryClientTest extends StandInRegistries {

    private static final String DIGEST = "sha256:" + "0".repeat(64);

    private static final int FOUR_MIB = 4 * 1024 * 1024;

    @Test
    void onlyHttpsIsCalled() {
        for (String address : List.of("http://" + TestNetwork.REGISTRY + ":" + registry.port() + "/", "/no-host",
                "https:/no-host")) {
            Call call = new Call("GET", URI.create(address), null, null, Duration.ofSeconds(5));
            assertEquals(ImageStoreFault.FORBIDDEN_ADDRESS, fault(() -> client.send(call, null, response -> null)),
                    address);
        }
        assertEquals(List.of(), asked(registry));
    }

    /** A plain registry with a password file has no tokens. */
    @Test
    void aRegistryWithoutTokensGetsTheLoginItself() {
        registry.stubFor(any(anyUrl()).atPriority(HIGH + 1)
                .willReturn(refusal(401).withHeader("WWW-Authenticate", "Basic realm=\"TEST\"")));
        registry.stubFor(any(anyUrl()).atPriority(HIGH).withHeader("Authorization", equalTo(basic()))
                .willReturn(aResponse().withStatus(200)));

        assertTrue(own().hasBlob(DIGEST));
    }

    @Test
    void aTokenGoesBeforeTheLoginAlsoWhenItIsNamedLast() {
        String realm = at(TestNetwork.ELSEWHERE, elsewhere) + "/token";
        registry.stubFor(any(anyUrl()).atPriority(HIGH + 1).willReturn(refusal(401).withHeader("WWW-Authenticate",
                "Basic realm=\"TEST, a registry\", Bearer realm=\"" + realm + "\",service=\"TEST-service\"")));
        registry.stubFor(any(anyUrl()).atPriority(HIGH).withHeader("Authorization", equalTo("Bearer own"))
                .willReturn(aResponse().withStatus(200)));
        elsewhere.stubFor(get(tokenPath()).willReturn(token("own")));

        assertTrue(own().hasBlob(DIGEST));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Bearer", "Bearer realm=\"\"", "Bearer realm=\"http://elsewhere.test/token\"",
            "Bearer realm=\"not an address\""})
    void aLoginIsUsedWhenTheTokenHasNoUsableRealm(String bearer) {
        registry.stubFor(any(anyUrl()).atPriority(HIGH + 1)
                .willReturn(refusal(401).withHeader("WWW-Authenticate", "Basic realm=\"x\", " + bearer)));
        registry.stubFor(any(anyUrl()).atPriority(HIGH).withHeader("Authorization", equalTo(basic()))
                .willReturn(aResponse().withStatus(200)));

        assertTrue(own().hasBlob(DIGEST));
    }

    @Test
    void aTokenWithoutARealmAloneIsAForbiddenAddress() {
        registry.stubFor(any(anyUrl()).atPriority(HIGH)
                .willReturn(refusal(401).withHeader("WWW-Authenticate", "Bearer")));

        assertEquals(ImageStoreFault.FORBIDDEN_ADDRESS, fault(() -> own().hasBlob(DIGEST)));
    }

    /** Another port is another service, and it can belong to somebody else. */
    @Test
    void aServiceOnAnotherPortOfTheRegistryGetsNoLogin() {
        String neighbour = at(TestNetwork.REGISTRY, elsewhere);
        registry.stubFor(any(anyUrl()).atPriority(HIGH + 1)
                .willReturn(refusal(401).withHeader("WWW-Authenticate", "Basic realm=\"TEST\"")));
        registry.stubFor(get(anyUrl()).atPriority(HIGH).withHeader("Authorization", equalTo(basic()))
                .willReturn(aResponse().withStatus(307).withHeader("Location", neighbour + "/document")));
        registry.stubFor(post(anyUrl()).atPriority(HIGH).withHeader("Authorization", equalTo(basic()))
                .willReturn(aResponse().withStatus(202).withHeader("Location", neighbour + "/upload")));
        elsewhere.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(200)));

        own().manifest(DIGEST);
        own().upload(new byte[] {1});

        assertEquals(List.of("/document", "/upload"), requests(elsewhere).stream()
                .map(request -> URI.create(request.getUrl()).getPath()).toList());
        requests(elsewhere).forEach(request -> assertNull(request.getHeader("Authorization"), request.getUrl()));
    }

    /** The registry names the realm, so the login goes there. The token is for the registry alone. */
    @Test
    void aTokenServerOnAnotherPortOfTheRegistryGetsTheLoginAndNoToken() {
        String neighbour = at(TestNetwork.REGISTRY, elsewhere);
        registry.stubFor(any(anyUrl()).atPriority(HIGH + 1).willReturn(refusal(401)
                .withHeader("WWW-Authenticate", "Bearer realm=\"" + neighbour + "/token\"")));
        registry.stubFor(any(anyUrl()).atPriority(HIGH).withHeader("Authorization", equalTo("Bearer own"))
                .willReturn(aResponse().withStatus(307).withHeader("Location", neighbour + "/document")));
        elsewhere.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(200)));
        elsewhere.stubFor(get(tokenPath()).willReturn(token("own")));

        own().manifest(DIGEST);

        assertEquals(2, requests(elsewhere).size());
        assertEquals(basic(), requests(elsewhere).getFirst().getHeader("Authorization"));
        assertNull(requests(elsewhere).getLast().getHeader("Authorization"));
    }

    @Test
    void aRefusalThatAsksForNothingIsARefusedLogin() {
        registry.stubFor(any(anyUrl()).atPriority(HIGH).willReturn(refusal(401)));

        assertEquals(ImageStoreFault.REFUSED_LOGIN, fault(() -> own().hasBlob(DIGEST)));
    }

    /** A token in a header must not be able to add a header, and a token server must not send the login on. */
    @Test
    void aTokenServerThatAnswersBadlyIsARefusedLogin() {
        registry.stubFor(any(anyUrl()).atPriority(HIGH).willReturn(challenge()));

        elsewhere.stubFor(get(tokenPath()).willReturn(token("TEST\\r\\nX-Other: 1")));
        assertEquals(ImageStoreFault.REFUSED_LOGIN, fault(() -> own().hasBlob(DIGEST)));

        elsewhere.stubFor(get(tokenPath()).willReturn(aResponse().withStatus(307)
                .withHeader("Location", at(TestNetwork.SOURCE, source) + "/token")));
        assertEquals(ImageStoreFault.REFUSED_LOGIN, fault(() -> own().hasBlob(DIGEST)));
        assertEquals(List.of(), asked(source));

        elsewhere.stubFor(get(tokenPath()).willReturn(refusal(503)));
        assertEquals(ImageStoreFault.UNREACHABLE, fault(() -> own().hasBlob(DIGEST)));
    }

    /** The registry takes the login. To ask for a token again would change nothing. */
    @Test
    void aLoginThatMayNotDoThisIsARefusedWrite() {
        registry.stubFor(any(anyUrl()).atPriority(HIGH).willReturn(challenge(",error=\"insufficient_scope\"")));
        elsewhere.stubFor(get(tokenPath()).willReturn(token("own")));

        RegistryRepository own = own();
        assertEquals(ImageStoreFault.REFUSED_WRITE, fault(() -> own.hasBlob(DIGEST)));
        assertEquals(1, asked(elsewhere).size());

        assertEquals(ImageStoreFault.REFUSED_WRITE, fault(() -> own.hasBlob(DIGEST)));
        assertEquals(1, asked(elsewhere).size());
    }

    @Test
    void aPartThatAStrangersTokenMayNotReadIsBlockMissing() {
        source.stubFor(any(anyUrl()).willReturn(challenge(",error=\"insufficient_scope\"")));
        elsewhere.stubFor(get(tokenPath()).willReturn(token("stranger")));

        assertEquals(ImageStoreFault.BLOCK_MISSING, fault(() -> published(client).manifest(DIGEST)));
    }

    @Test
    void aCallAfterTheCloseIsStopped() {
        RegistryClient closed = TestNetwork.client();
        closed.close();

        assertEquals(ImageStoreFault.STOPPED, fault(() -> published(closed).manifest(DIGEST)));
    }

    @Test
    void aCircleOfRedirectsEnds() {
        source.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(302).withHeader("Location", "/again")));

        assertEquals(ImageStoreFault.UNREACHABLE, fault(() -> published(client).manifest(DIGEST)));
        assertEquals(4, asked(source).size());
    }

    /** A longer one is not cut: its first part could be the very bytes that were asked for. */
    @Test
    void aDocumentAboveTheBoundIsRefused() {
        source.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(200).withBody(new byte[FOUR_MIB])));
        assertEquals(FOUR_MIB, published(client).manifest(DIGEST).length);

        source.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(200).withBody(new byte[FOUR_MIB + 1])));
        assertEquals(ImageStoreFault.BLOCK_CHANGED, fault(() -> published(client).manifest(DIGEST)));
    }

    /** Each byte comes in time, so no limit for one wait would end this. */
    @Test
    void aLayerThatDripsIsTimedOut() {
        source.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(200).withBody(new byte[2_000])
                .withChunkedDribbleDelay(200, 20_000)));
        RegistryClient.Limits limits = new RegistryClient.Limits(TestNetwork.LIMITS.lookup(), TestNetwork.LIMITS.connect(),
                TestNetwork.LIMITS.silence(), TestNetwork.LIMITS.document(), Duration.ofSeconds(1),
                TestNetwork.LIMITS.connections());

        try (RegistryClient hurried = TestNetwork.client(limits)) {
            assertEquals(ImageStoreFault.TIMED_OUT,
                    fault(() -> published(hurried).layer(DIGEST, content -> content.readAllBytes().length)));
        }
    }

    @Test
    void theApiOfDockerHubHasAnotherNameThanItsImages() {
        List<String> names = new CopyOnWriteArrayList<>();
        HostLookup nowhere = host -> {
            names.add(host);
            throw new UnknownHostException("TEST");
        };

        try (RegistryClient recording = client(nowhere)) {
            assertEquals(ImageStoreFault.UNREACHABLE,
                    fault(() -> RegistryRepository.published(recording, "docker.io", "library/test").manifest(DIGEST)));
            assertEquals(ImageStoreFault.UNREACHABLE,
                    fault(() -> RegistryRepository.published(recording, "docker.io:443", "library/test").manifest(DIGEST)));
        }
        assertEquals(List.of("registry-1.docker.io", "registry-1.docker.io"), names);
    }

    /** The address of a cloud's metadata service, beside one that is fine. */
    @Test
    void aNameWithOneForbiddenAddressIsNotCalled() {
        HostLookup mixed = host -> new InetAddress[] {TestNetwork.lookup(host)[0], InetAddress.getByName("169.254.169.254")};

        try (RegistryClient mixing = client(mixed)) {
            assertEquals(ImageStoreFault.FORBIDDEN_ADDRESS, fault(() -> published(mixing).manifest(DIGEST)));
        }
        assertEquals(List.of(), asked(source));
    }

    private static String basic() {
        return "Basic " + Base64.getEncoder().encodeToString((USER + ":" + SECRET).getBytes(StandardCharsets.UTF_8));
    }

    private static RegistryClient client(HostLookup lookup) {
        return new RegistryClient(lookup, TestNetwork.tls(), TestNetwork.LIMITS);
    }

    private RegistryRepository own() {
        return RegistryRepository.own(client, login(), "spire-check", RegistryRepository.PULL_AND_PUSH);
    }

    private RegistryRepository published(RegistryClient by) {
        return RegistryRepository.published(by, TestNetwork.SOURCE + ":" + source.httpsPort(), "team/base");
    }

    private static ImageStoreFault fault(Runnable call) {
        return assertThrows(ImageStoreException.class, call::run).fault();
    }
}
