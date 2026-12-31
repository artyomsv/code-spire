package dev.codespire.imagestore;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.MappingBuilder;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.matching.UrlPathPattern;
import com.github.tomakehurst.wiremock.matching.UrlPattern;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.head;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;

/**
 * Stand-ins over HTTPS: the operator's registry, which is empty and takes everything, the one of the published parts, and
 * a third server that gives tokens and layers. Their refusals hold a text that must not come out.
 */
abstract class StandInRegistries {

    static final String HIDDEN = "TEST-hidden-answer";

    static final String USER = "TEST-user";

    static final String SECRET = "TEST-SECRET-NOT-REAL";

    static final String REPOSITORY = "/v2/team/spire-check/";

    /** Answers when no other rule of a server fits. */
    static final int LOW = 10;

    /** Answers before the usual rules of a server. */
    static final int HIGH = 1;

    WireMockServer registry;

    WireMockServer source;

    WireMockServer elsewhere;

    RegistryClient client;

    @BeforeEach
    void start() {
        registry = server();
        source = server();
        elsewhere = server();
        client = TestNetwork.client();
        takesEverything(null);
    }

    @AfterEach
    void stop() {
        client.close();
        registry.stop();
        source.stop();
        elsewhere.stop();
    }

    private static WireMockServer server() {
        WireMockServer server = new WireMockServer(options().dynamicPort().dynamicHttpsPort()
                .keystorePath(TestNetwork.keyStore().toString())
                .keystoreType("PKCS12")
                .keystorePassword(TestNetwork.PASSWORD)
                .keyManagerPassword(TestNetwork.PASSWORD));
        server.start();
        return server;
    }

    /** @param token a pattern for the token that every request needs; null for a registry that asks for none */
    void takesEverything(String token) {
        registry.resetAll();
        if (token != null) {
            registry.stubFor(any(anyUrl()).atPriority(LOW).willReturn(challenge()));
        }
        registry.stubFor(with(token, head(anyUrl())).willReturn(aResponse().withStatus(404)));
        registry.stubFor(with(token, post(urlEqualTo(REPOSITORY + "blobs/uploads/")))
                .willReturn(aResponse().withStatus(202).withHeader("Location", "/upload/TEST?state=TEST")));
        registry.stubFor(with(token, put(anyUrl())).willReturn(aResponse().withStatus(201)));
        registry.stubFor(with(token, delete(anyUrl())).willReturn(aResponse().withStatus(202)));
    }

    private static MappingBuilder with(String token, MappingBuilder request) {
        return token == null ? request : request.withHeader("Authorization", matching("Bearer " + token));
    }

    ResponseDefinitionBuilder challenge() {
        return challenge("");
    }

    /** @param more what the registry says after its question */
    ResponseDefinitionBuilder challenge(String more) {
        return refusal(401).withHeader("WWW-Authenticate",
                "Bearer realm=\"" + at(TestNetwork.ELSEWHERE, elsewhere) + "/token\",service=\"TEST-service\"" + more);
    }

    static ResponseDefinitionBuilder refusal(int status) {
        return aResponse().withStatus(status).withBody("{\"errors\":[{\"message\":\"" + HIDDEN + "\"}]}");
    }

    static ResponseDefinitionBuilder token(String token) {
        return aResponse().withStatus(200).withBody("{\"token\":\"" + token + "\"}");
    }

    /** The published parts, for everyone. */
    Published published() {
        return new Published(TestNetwork.SOURCE + ":" + source.httpsPort());
    }

    void serve(Published published) {
        serve(source, published);
    }

    static void serve(WireMockServer server, Published published) {
        published.manifests.forEach((digest, document) -> server.stubFor(
                get(urlEqualTo("/v2/" + document.repository() + "/manifests/" + digest))
                        .willReturn(aResponse().withStatus(200).withBody(document.content()))));
        published.blobs.forEach((digest, document) -> server.stubFor(get(sourceBlob(published, digest))
                .willReturn(aResponse().withStatus(200).withBody(document.content()))));
    }

    static UrlPattern sourceBlob(Published published, String digest) {
        return urlEqualTo("/v2/" + published.blobs.get(digest).repository() + "/blobs/" + digest);
    }

    RegistryLogin login() {
        return new RegistryLogin(RegistryAddress.of(TestNetwork.REGISTRY + ":" + registry.httpsPort(), "team"), USER,
                SECRET);
    }

    static String at(String host, WireMockServer server) {
        return "https://" + host + ":" + server.httpsPort();
    }

    static UrlPathPattern tokenPath() {
        return urlPathEqualTo("/token");
    }

    /** What a server was asked, in order, as {@code METHOD path}. */
    static List<String> asked(WireMockServer server) {
        return requests(server).stream().map(request -> request.getMethod().getName() + " " + request.getUrl()).toList();
    }

    static List<LoggedRequest> requests(WireMockServer server) {
        return server.getAllServeEvents().reversed().stream().map(ServeEvent::getRequest).toList();
    }
}
