package dev.codespire.imagestore;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Set;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The test of a login, which must give the answer that a real save would get. */
class RegistryProbeTest extends SmallImage {

    @Test
    void aGoodRegistryPassesAndNothingStays() throws IOException {
        try (KeepingRegistry keeping = new KeepingRegistry()) {
            store.test(login(keeping));
            store.close();

            assertEquals(List.of("application/octet-stream", "application/octet-stream", MediaTypes.MANIFEST,
                    MediaTypes.INDEX), keeping.kinds);
            // Rights and existence are given for each repository, so another one could give the opposite answer.
            keeping.asked.forEach(request -> assertTrue(request.contains(" " + REPOSITORY), request));
            // A tag would keep the image from a clean-up of the registry.
            keeping.written.forEach(path -> assertTrue(path.contains("/sha256:"), path));
            assertEquals(Set.of(), keeping.kept.keySet());
        }
    }

    /** The parts in the order of their write: a layer, a config, a platform, the index. */
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3})
    void aPartThatIsNotKeptFailsTheTest(int part) throws IOException {
        try (KeepingRegistry keeping = new KeepingRegistry()) {
            keeping.forgets = part;

            assertEquals(ImageStoreFault.REFUSED_WRITE, fault(() -> store.test(login(keeping))));
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3})
    void aTestThatIsRefusedHalfwayLeavesNothing(int part) throws IOException {
        try (KeepingRegistry keeping = new KeepingRegistry()) {
            keeping.refuses = part;

            assertEquals(ImageStoreFault.REFUSED_WRITE, fault(() -> store.test(login(keeping))));
            store.close();

            assertEquals(part, keeping.written.size());
            assertEquals(Set.of(), keeping.kept.keySet());
        }
    }

    @Test
    void aSlowDeletionNeitherChangesTheResultNorHoldsItUp() throws IOException {
        try (KeepingRegistry keeping = new KeepingRegistry()) {
            keeping.deletionTakes = Duration.ofSeconds(30);
            long begin = System.nanoTime();

            store.test(login(keeping));
            store.close();

            assertTrue(Duration.ofNanos(System.nanoTime() - begin).toSeconds() < 15);
            assertEquals(4, keeping.kept.size());
        }
    }

    @Test
    void aRegistryThatKeepsNothingFailsItsTest() {
        registry.stubFor(post(anyUrl()).willReturn(aResponse().withStatus(202).withHeader("Location", "/upload/TEST")));
        registry.stubFor(get(anyUrl()).willReturn(aResponse().withStatus(404)));
        assertEquals(ImageStoreFault.REFUSED_WRITE, fault(() -> store.test(login())));

        registry.stubFor(get(anyUrl()).willReturn(aResponse().withStatus(200).withBody(HIDDEN)));
        assertEquals(ImageStoreFault.REFUSED_WRITE, fault(() -> store.test(login())));
    }

    private static RegistryLogin login(KeepingRegistry registry) {
        return new RegistryLogin(RegistryAddress.of(TestNetwork.REGISTRY + ":" + registry.port(), "team"), USER, SECRET);
    }
}
