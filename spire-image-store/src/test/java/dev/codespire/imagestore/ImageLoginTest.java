package dev.codespire.imagestore;

import com.github.tomakehurst.wiremock.stubbing.Scenario;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.head;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.request;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Where a login and a token go in a whole save, and what of them comes out. */
class ImageLoginTest extends SmallImage {

    @Test
    void aTokenThatEndsDuringTheCopyIsRenewedOnce() {
        needsATokenThatEnds();
        registry.stubFor(head(urlEqualTo(REPOSITORY + "blobs/" + layer(1))).atPriority(HIGH)
                .withHeader("Authorization", equalTo("Bearer first")).willReturn(challenge()));

        store.save(composed, login(), GO_ON);

        assertEquals(2, asked(elsewhere).size());
        assertEquals(1, puts(layer(1)).size());
        assertTrue(asked(registry).getLast().startsWith("PUT " + REPOSITORY + "manifests/"));
    }

    /** The bytes of the first try are gone, so the layer is read again from where it is published. */
    @Test
    void aLayerWhoseUploadIsRefusedForItsTokenIsSentAgain() {
        needsATokenThatEnds();
        registry.stubFor(put(urlPathMatching("/upload/.*")).atPriority(HIGH)
                .withQueryParam("digest", equalTo(layer(1)))
                .withHeader("Authorization", equalTo("Bearer first")).willReturn(challenge()));

        store.save(composed, login(), GO_ON);

        assertEquals(2, puts(layer(1)).size());
        assertIsLayer(layer(1), puts(layer(1)).getLast());
        assertEquals(2, asked(elsewhere).size());
    }

    /** At each place where a copy asks: while it looks, while it begins an upload, and while it sends. */
    @ParameterizedTest
    @ValueSource(strings = {"HEAD", "POST", "PUT"})
    void aSecondRefusalOfANewTokenIsARefusedLogin(String method) {
        needsATokenThatEnds();
        registry.stubFor(request(method, anyUrl()).atPriority(HIGH)
                .willReturn(challenge()));

        assertEquals(ImageStoreFault.REFUSED_LOGIN, saveFails());
    }

    @Test
    void theLoginGoesToTheTokenRealmOfItsOwnRegistryOnly() {
        takesEverything("own");
        elsewhere.stubFor(get(tokenPath()).withQueryParam("scope", containing("spire-check:pull,push"))
                .willReturn(token("own")));
        elsewhere.stubFor(get(tokenPath()).withQueryParam("scope", equalTo("repository:team/jdk:pull"))
                .willReturn(token("stranger")));
        // The source asks a stranger for a token too, sends a layer from another host, and so does the upload.
        source.stubFor(get(sourceBlob(published, layer(1))).atPriority(HIGH)
                .withHeader("Authorization", equalTo("Bearer stranger"))
                .willReturn(aResponse().withStatus(307)
                        .withHeader("Location", at(TestNetwork.ELSEWHERE, elsewhere) + "/layer")));
        source.stubFor(get(sourceBlob(published, layer(1))).atPriority(HIGH + 1).willReturn(challenge()));
        elsewhere.stubFor(get(urlEqualTo("/layer"))
                .willReturn(aResponse().withStatus(200).withBody(published.blobs.get(layer(1)).content())));
        registry.stubFor(post(anyUrl()).atPriority(HIGH).withHeader("Authorization", equalTo("Bearer own"))
                .willReturn(aResponse().withStatus(202)
                        .withHeader("Location", at(TestNetwork.ELSEWHERE, elsewhere) + "/store")));
        elsewhere.stubFor(put(urlPathMatching("/store")).willReturn(aResponse().withStatus(201)));

        store.save(composed, login(), GO_ON);

        String basic = "Basic " + Base64.getEncoder()
                .encodeToString((USER + ":" + SECRET).getBytes(StandardCharsets.UTF_8));
        List<LoggedRequest> own = requests(elsewhere).stream().filter(request -> basic.equals(authorization(request)))
                .toList();
        assertEquals(1, own.size());
        assertTrue(own.getFirst().getUrl().startsWith("/token?service=TEST-service&scope="), own.getFirst().getUrl());
        List<LoggedRequest> others = requests(elsewhere).stream().filter(request -> !own.contains(request)).toList();
        assertEquals(5, others.size(), "a token, a layer and three uploads: " + asked(elsewhere));
        others.forEach(request -> assertNull(authorization(request), request.getUrl()));
        requests(source).forEach(request -> assertTrue(authorization(request) == null
                || authorization(request).equals("Bearer stranger"), request.getUrl()));
        requests(registry).forEach(request -> assertTrue(authorization(request) == null
                || authorization(request).equals("Bearer own"), request.getUrl()));
    }

    enum Way { LAYER, UPLOAD, TOKEN }

    @ParameterizedTest
    @EnumSource(Way.class)
    void aRedirectToPlainHttpOrToAForbiddenAddressIsRefused(Way way) {
        elsewhere.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(200)
                .withBody(published.blobs.get(layer(0)).content())));
        for (String place : List.of("http://" + TestNetwork.ELSEWHERE + ":" + elsewhere.port() + "/place",
                at(TestNetwork.LOOPBACK, elsewhere) + "/place")) {
            switch (way) {
                case LAYER -> source.stubFor(get(sourceBlob(published, layer(0)))
                        .willReturn(aResponse().withStatus(307).withHeader("Location", place)));
                case UPLOAD -> registry.stubFor(post(anyUrl())
                        .willReturn(aResponse().withStatus(202).withHeader("Location", place)));
                case TOKEN -> registry.stubFor(any(anyUrl()).atPriority(HIGH)
                        .willReturn(refusal(401).withHeader("WWW-Authenticate", "Bearer realm=\"" + place + "\"")));
            }

            assertEquals(ImageStoreFault.FORBIDDEN_ADDRESS, saveFails(), place);
        }
        assertEquals(List.of(), asked(elsewhere));
    }

    @Test
    void noExceptionNamesTheHostTheUserOrTheAnswer() {
        List<Exception> failures = new ArrayList<>();
        for (int status : new int[] {400, 403, 500}) {
            registry.stubFor(any(anyUrl()).atPriority(HIGH).willReturn(refusal(status)));
            failures.add(failure(() -> store.save(composed, login(), GO_ON)));
            failures.add(failure(() -> store.test(login())));
        }
        registry.stubFor(any(anyUrl()).atPriority(HIGH).willReturn(challenge()));
        elsewhere.stubFor(any(anyUrl()).willReturn(refusal(401)));
        failures.add(failure(() -> store.test(login())));
        elsewhere.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(200).withBody(HIDDEN)));
        failures.add(failure(() -> store.test(login())));
        RegistryLogin nobody = login();
        registry.stop();
        failures.add(failure(() -> store.test(nobody)));

        assertEquals(9, failures.size());
        for (Exception failure : failures) {
            assertSame(ImageStoreException.class, failure.getClass());
            assertNull(failure.getCause());
            assertEquals(0, failure.getSuppressed().length);
            for (String hidden : List.of("registry.test", "elsewhere.test", USER, SECRET, HIDDEN)) {
                assertFalse(failure.toString().contains(hidden), failure.toString());
            }
        }
    }

    /** The first token is "first" and the next one "second". The registry takes both, until a test says otherwise. */
    private void needsATokenThatEnds() {
        takesEverything("(first|second)");
        elsewhere.stubFor(get(tokenPath()).inScenario("tokens").whenScenarioStateIs(Scenario.STARTED)
                .willReturn(token("first")).willSetStateTo("one given"));
        elsewhere.stubFor(get(tokenPath()).inScenario("tokens").whenScenarioStateIs("one given")
                .willReturn(token("second")));
    }

    private static String authorization(LoggedRequest request) {
        return request.getHeader("Authorization");
    }

    private static Exception failure(Runnable call) {
        return assertThrows(Exception.class, call::run);
    }
}
