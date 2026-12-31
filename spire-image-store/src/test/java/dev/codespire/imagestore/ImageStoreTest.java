package dev.codespire.imagestore;

import com.github.tomakehurst.wiremock.common.Gzip;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import dev.codespire.contract.work.CheckImage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.head;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.request;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ImageStoreTest extends StandInRegistries {

    private static final BooleanSupplier GO_ON = () -> true;

    private Published published;

    private CheckImage image;

    private ImageStore store;

    private ComposedImage composed;

    @BeforeEach
    void compose() {
        published = published();
        image = published.small();
        serve(published);
        store = new ImageStore(client);
        composed = store.compose(image);
    }

    @Test
    void anImageThatIsThereIsNotSentAgain() {
        has(composed.digest(), platformManifest(), composed.tag());

        String name = store.save(composed, login(), GO_ON);

        assertEquals(TestNetwork.REGISTRY + ":" + registry.httpsPort() + "/team/spire-check@" + composed.digest(), name);
        assertEquals(Stream.of(composed.digest(), platformManifest(), composed.tag())
                .map(document -> "HEAD " + REPOSITORY + "manifests/" + document).toList(), asked(registry));
    }

    /** Without its tag the image is what a clean-up of the registry takes. */
    @Test
    void aTagThatWasNotWrittenIsWrittenByTheNextSave() {
        registry.stubFor(put(urlEqualTo(REPOSITORY + "manifests/" + composed.tag())).willReturn(refusal(500)));
        assertEquals(ImageStoreFault.UNREACHABLE, saveFails());
        takesEverything(null);
        has(composed.digest(), platformManifest());

        store.save(composed, login(), GO_ON);

        assertEquals(List.of("PUT " + REPOSITORY + "manifests/" + composed.tag()), writes());
        assertArrayEquals(composed.index(), requests(registry).getLast().getBody());
    }

    @Test
    void anImageThatLostAPlatformIsWrittenAgain() {
        has(composed.digest(), composed.tag());

        store.save(composed, login(), GO_ON);

        assertEquals(List.of("PUT " + REPOSITORY + "manifests/" + platformManifest(),
                "PUT " + REPOSITORY + "manifests/" + composed.digest()), manifestPuts());
        assertEquals(1, puts(layer(0)).size());
    }

    /** A document that names something the registry does not have yet is refused by many registries. */
    @Test
    void everythingIsWrittenBeforeWhatPointsToIt() {
        store.save(composed, login(), GO_ON);

        Platform platform = composed.platforms().getFirst();
        String upload = "PUT /upload/TEST?state=TEST&digest=";
        assertEquals(List.of(
                upload + encoded(layer(0)),
                upload + encoded(layer(1)),
                upload + encoded(Digests.of(platform.config())),
                "PUT " + REPOSITORY + "manifests/" + Digests.of(platform.manifest()),
                "PUT " + REPOSITORY + "manifests/" + composed.digest(),
                "PUT " + REPOSITORY + "manifests/" + image.key().substring(0, 40)),
                asked(registry).stream().filter(request -> request.startsWith("PUT")).toList());
    }

    @Test
    void theRegistryGetsTheSameBytesAndTheirKind() {
        store.save(composed, login(), GO_ON);

        List<LoggedRequest> puts = requests(registry).stream()
                .filter(request -> request.getMethod().getName().equals("PUT")).toList();
        assertIsLayer(layer(0), puts.get(0));
        assertIsLayer(layer(1), puts.get(1));
        assertArrayEquals(composed.platforms().getFirst().config(), puts.get(2).getBody());
        assertArrayEquals(composed.platforms().getFirst().manifest(), puts.get(3).getBody());
        assertEquals("application/vnd.oci.image.manifest.v1+json", puts.get(3).getHeader("Content-Type"));
        assertArrayEquals(composed.index(), puts.get(4).getBody());
        assertEquals("application/vnd.oci.image.index.v1+json", puts.get(4).getHeader("Content-Type"));
    }

    @Test
    void onlyMissingLayersAreCopied() {
        registry.stubFor(head(urlEqualTo(REPOSITORY + "blobs/" + layer(0))).willReturn(aResponse().withStatus(200)));

        store.save(composed, login(), GO_ON);

        assertEquals(List.of(), puts(layer(0)));
        assertEquals(1, puts(layer(1)).size());
        source.verify(0, getRequestedFor(
                sourceBlob(published, layer(0))));
    }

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
    void aStoppedCallerEndsTheCopyBetweenTwoLayers() {
        assertEquals(ImageStoreFault.STOPPED, saveFails(allows(2)));

        assertEquals(1, puts(layer(0)).size());
        assertEquals(List.of(), puts(layer(1)));
        assertEquals(List.of(), manifestPuts());
    }

    /** One layer can take many minutes. The questions are: the start, the first layer, and one for each mebibyte. */
    @Test
    void aStoppedCallerDoesNotWaitForALargeLayer() {
        published.layerBytes = 3 * 1024 * 1024;
        CheckImage large = published.small();
        serve(published);
        ComposedImage largeOne = store.compose(large);

        assertEquals(ImageStoreFault.STOPPED, fault(() -> store.save(largeOne, login(), allows(3))));

        String next = largeOne.platforms().getFirst().layers().getLast().digest();
        assertFalse(asked(registry).contains("HEAD " + REPOSITORY + "blobs/" + next), asked(registry).toString());
    }

    /** The questions are: the start, two layers, a config, a manifest, the index, the tag. */
    @ParameterizedTest
    @ValueSource(ints = {4, 5, 6})
    void aStoppedCallerWritesNoFurtherManifest(int questions) {
        assertEquals(ImageStoreFault.STOPPED, saveFails(allows(questions)));

        assertEquals(questions - 4, manifestPuts().size());
    }

    @Test
    void anInterruptedCallerIsStopped() {
        Thread.currentThread().interrupt();
        ImageStoreFault fault = saveFails();

        assertTrue(Thread.interrupted());
        assertEquals(ImageStoreFault.STOPPED, fault);
        assertEquals(List.of(), asked(registry));
    }

    /** The registry would find it too, but only one that checks. */
    @Test
    void aLayerThatIsNotTheBoundBytesIsNeverSentWhole() {
        byte[] other = published.blobs.get(layer(0)).content().clone();
        other[other.length - 1] ^= 1;
        source.stubFor(get(sourceBlob(published, layer(0))).willReturn(aResponse().withStatus(200).withBody(other)));

        assertEquals(ImageStoreFault.BLOCK_CHANGED, saveFails());
        assertEquals(List.of(), manifestPuts());
    }

    @Test
    void aRegistryThatRefusesTheWriteIsNamed() {
        registry.stubFor(post(anyUrl()).willReturn(refusal(403)));
        assertEquals(ImageStoreFault.REFUSED_WRITE, saveFails());

        registry.stubFor(post(anyUrl()).willReturn(refusal(500)));
        assertEquals(ImageStoreFault.UNREACHABLE, saveFails());
    }

    @Test
    void aPartThatAStrangerCannotReadIsBlockMissing() {
        CheckImage other = published.javaAndMaven();
        serve(published);
        String base = "/v2/team/base/manifests/" + Published.digestOf(other.base());
        for (int status : new int[] {404, 403}) {
            source.stubFor(get(urlEqualTo(base)).willReturn(refusal(status)));
            assertEquals(ImageStoreFault.BLOCK_MISSING, fault(() -> store.compose(other)), "status " + status);
        }

        source.stubFor(get(urlEqualTo(base)).willReturn(challenge()));
        elsewhere.stubFor(get(tokenPath()).willReturn(refusal(403)));
        assertEquals(ImageStoreFault.BLOCK_MISSING, fault(() -> store.compose(other)), "no token");
    }

    /** The other side is not silent for long enough, so only the limit for the whole request can end it. */
    @Test
    void aRequestThatTakesTooLongIsTimedOut() {
        registry.stubFor(head(anyUrl()).willReturn(aResponse().withStatus(404).withFixedDelay(20_000)));
        RegistryClient.Limits limits = new RegistryClient.Limits(TestNetwork.LIMITS.lookup(), TestNetwork.LIMITS.connect(),
                TestNetwork.LIMITS.silence(), Duration.ofSeconds(1), TestNetwork.LIMITS.layer());

        long begin = System.nanoTime();
        try (ImageStore hurried = new ImageStore(TestNetwork.client(limits))) {
            assertEquals(ImageStoreFault.TIMED_OUT, fault(() -> hurried.save(composed, login(), GO_ON)));
        }
        assertTrue(Duration.ofNanos(System.nanoTime() - begin).toSeconds() < 15);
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

    @Test
    void aRegistryThatKeepsNothingFailsItsTest() {
        registry.stubFor(post(anyUrl()).willReturn(aResponse().withStatus(202).withHeader("Location", "/upload/TEST")));
        registry.stubFor(get(anyUrl()).willReturn(aResponse().withStatus(404)));
        assertEquals(ImageStoreFault.REFUSED_WRITE, fault(() -> store.test(login())));

        registry.stubFor(get(anyUrl()).willReturn(aResponse().withStatus(200).withBody(HIDDEN)));
        assertEquals(ImageStoreFault.REFUSED_WRITE, fault(() -> store.test(login())));
        assertTrue(asked(registry).stream().anyMatch(request -> request.startsWith("DELETE")));
    }

    @Test
    void anArchiveHoldsOnePlatformInBothForms() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        store.writeArchive(composed, "linux", "amd64", out);
        Map<String, byte[]> files = TarReader.files(out.toByteArray());

        Platform platform = composed.platforms().getFirst();
        List<String> blobs = Stream.of(Digests.of(platform.manifest()), Digests.of(platform.config()), layer(0), layer(1))
                .map(digest -> "blobs/sha256/" + digest.substring(7)).toList();
        assertEquals(Stream.concat(Stream.of("oci-layout", "index.json", "manifest.json", "blobs/", "blobs/sha256/"),
                blobs.stream()).toList(), List.copyOf(files.keySet()));
        assertArrayEquals(platform.manifest(), files.get(blobs.get(0)));
        assertArrayEquals(platform.config(), files.get(blobs.get(1)));
        assertArrayEquals(published.blobs.get(layer(0)).content(), files.get(blobs.get(2)));
        assertArrayEquals(published.blobs.get(layer(1)).content(), files.get(blobs.get(3)));
        String tag = image.key().substring(0, 40);
        assertEquals("[{\"Config\":\"" + blobs.get(1) + "\",\"RepoTags\":[\"spire-check:" + tag + "\"],\"Layers\":[\""
                + blobs.get(2) + "\",\"" + blobs.get(3) + "\"]}]",
                new String(files.get("manifest.json"), StandardCharsets.UTF_8));
        assertEquals("docker.io/library/spire-check:" + tag, Published.json(files.get("index.json")).path("manifests")
                .get(0).path("annotations").path("io.containerd.image.name").asText());
    }

    @Test
    void anArchiveForAnotherProcessorIsBlockMissing() {
        assertEquals(ImageStoreFault.BLOCK_MISSING,
                fault(() -> store.writeArchive(composed, "linux", "arm64", OutputStream.nullOutputStream())));
    }

    /** The daemon closed the connection, for example. That says nothing about a registry. */
    @Test
    void aFailureOfTheReceiverOfAnArchiveIsItsOwn() {
        ByteArrayOutputStream whole = new ByteArrayOutputStream();
        store.writeArchive(composed, "linux", "amd64", whole);
        // The last place with its name is the header of the layer. Its bytes begin 512 later.
        int insideTheLayer = whole.toString(StandardCharsets.ISO_8859_1).lastIndexOf(layer(0).substring(7)) + 512 + 10;
        OutputStream closed = new OutputStream() {

            private int left = insideTheLayer;

            @Override
            public void write(int value) throws IOException {
                if (--left < 0) {
                    throw new IOException("TEST closed");
                }
            }
        };

        UncheckedIOException failed = assertThrows(UncheckedIOException.class,
                () -> store.writeArchive(composed, "linux", "amd64", closed));
        assertEquals("TEST closed", failed.getCause().getMessage());
    }

    /** The first token is "first" and the next one "second". The registry takes both, until a test says otherwise. */
    private void needsATokenThatEnds() {
        takesEverything("(first|second)");
        elsewhere.stubFor(get(tokenPath()).inScenario("tokens").whenScenarioStateIs(Scenario.STARTED)
                .willReturn(token("first")).willSetStateTo("one given"));
        elsewhere.stubFor(get(tokenPath()).inScenario("tokens").whenScenarioStateIs("one given")
                .willReturn(token("second")));
    }

    /**
     * WireMock keeps a body that begins like gzip unpacked. So the content is compared unpacked, and the length is that of
     * the packed bytes on the wire. {@link EarlyRefusalTest} compares the bytes of an upload themselves.
     */
    private void assertIsLayer(String digest, LoggedRequest request) {
        byte[] layer = published.blobs.get(digest).content();
        assertTrue(request.getUrl().endsWith("digest=" + encoded(digest)), request.getUrl());
        assertEquals(String.valueOf(layer.length), request.getHeader("Content-Length"));
        assertArrayEquals(Gzip.unGzip(layer), request.getBody());
    }

    /** The registry has these documents already. */
    private void has(String... documents) {
        for (String document : documents) {
            registry.stubFor(head(urlEqualTo(REPOSITORY + "manifests/" + document))
                    .willReturn(aResponse().withStatus(200)));
        }
    }

    private String platformManifest() {
        return Digests.of(composed.platforms().getFirst().manifest());
    }

    private List<String> writes() {
        return asked(registry).stream().filter(request -> !request.startsWith("HEAD ")).toList();
    }

    private String layer(int index) {
        return composed.platforms().getFirst().layers().get(index).digest();
    }

    private List<LoggedRequest> puts(String digest) {
        return requests(registry).stream().filter(request -> request.getMethod().getName().equals("PUT")
                && request.getUrl().endsWith("digest=" + encoded(digest))).toList();
    }

    private List<String> manifestPuts() {
        return asked(registry).stream().filter(request -> request.startsWith("PUT " + REPOSITORY + "manifests/")).toList();
    }

    private static String encoded(String digest) {
        return digest.replace(":", "%3A");
    }

    private static String authorization(LoggedRequest request) {
        return request.getHeader("Authorization");
    }

    private static BooleanSupplier allows(int questions) {
        AtomicInteger asked = new AtomicInteger();
        return () -> asked.incrementAndGet() <= questions;
    }

    private ImageStoreFault saveFails() {
        return saveFails(GO_ON);
    }

    private ImageStoreFault saveFails(BooleanSupplier mayContinue) {
        return fault(() -> store.save(composed, login(), mayContinue));
    }

    private static ImageStoreFault fault(Runnable call) {
        return assertThrows(ImageStoreException.class, call::run).fault();
    }

    private static Exception failure(Runnable call) {
        return assertThrows(Exception.class, call::run);
    }
}
