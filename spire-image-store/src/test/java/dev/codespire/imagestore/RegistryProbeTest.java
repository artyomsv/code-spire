package dev.codespire.imagestore;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The test of a login, which must give the answer that a real save would get. */
class RegistryProbeTest extends SmallImage {

    @Test
    void aGoodRegistryPassesAndNothingStays() throws IOException {
        try (KeepingRegistry keeping = new KeepingRegistry()) {
            store.test(login(keeping));
            store.close();

            assertEquals(List.of("application/octet-stream", "application/octet-stream", MediaTypes.MANIFEST,
                    MediaTypes.INDEX, MediaTypes.INDEX), keeping.kinds);
            // Rights and existence are given for each repository, so another one could give the opposite answer.
            keeping.asked.forEach(request -> assertTrue(request.contains(" " + REPOSITORY), request));
            keeping.written.subList(0, 4).forEach(path -> assertTrue(path.contains("/sha256:"), path));
            assertEquals(Set.of(), keeping.kept.keySet());
        }
    }

    /** A registry can have a rule for tags. */
    @Test
    void theTagHasTheFormOfASavedImageAndIsNeverTheSame() throws IOException {
        try (KeepingRegistry keeping = new KeepingRegistry()) {
            store.test(login(keeping));
            store.test(login(keeping));

            String first = keeping.written.get(4);
            String second = keeping.written.get(9);
            String form = "[0-9a-f]{40}";
            assertTrue(composed.tag().matches(form), composed.tag());
            assertTrue(first.matches(REPOSITORY + "manifests/" + form), first);
            assertTrue(second.matches(REPOSITORY + "manifests/" + form), second);
            assertNotEquals(first, second);
        }
    }

    /** A token server can refuse the whole question when one right in it is not given. */
    @Test
    void aLoginThatMayNotDeletePassesAndIsTriedForThatOnce() throws IOException {
        try (KeepingRegistry keeping = new KeepingRegistry()) {
            keeping.realm = at(TestNetwork.ELSEWHERE, elsewhere) + "/token";
            elsewhere.stubFor(get(tokenPath()).willReturn(refusal(403)));
            elsewhere.stubFor(get(tokenPath()).withQueryParam("scope", equalTo("repository:team/spire-check:pull,push"))
                    .willReturn(token("own")));

            store.test(login(keeping));
            store.close();

            assertEquals(5, keeping.kept.size());
            assertEquals(2, asked(elsewhere).size());
        }
    }

    @Test
    void theRightToDeleteIsAskedForByTheRemovalOnly() throws IOException {
        try (KeepingRegistry keeping = new KeepingRegistry()) {
            keeping.realm = at(TestNetwork.ELSEWHERE, elsewhere) + "/token";
            elsewhere.stubFor(get(tokenPath()).willReturn(token("own")));
            elsewhere.stubFor(get(tokenPath())
                    .withQueryParam("scope", equalTo("repository:team/spire-check:pull,push,delete"))
                    .willReturn(token("remover")));

            store.test(login(keeping));
            store.close();

            assertEquals(Set.of(), keeping.kept.keySet());
        }
    }

    /** Nobody knows yet whether the login is good, so the removal does not try it. */
    @Test
    void aLoginThatWasNeverAcceptedIsNotTriedForADeletion() {
        registry.stubFor(any(anyUrl()).atPriority(HIGH).willReturn(challenge()));
        elsewhere.stubFor(get(tokenPath()).willReturn(refusal(503)));

        assertEquals(ImageStoreFault.UNREACHABLE, fault(() -> store.test(login())));
        store.close();

        assertEquals(1, asked(registry).size());
        assertEquals(1, asked(elsewhere).size());
    }

    @Test
    void aRegistryInTroubleIsNotAskedForADeletion() {
        registry.stubFor(any(anyUrl()).atPriority(HIGH).willReturn(refusal(503)));

        assertEquals(ImageStoreFault.UNREACHABLE, fault(() -> store.test(login())));
        store.close();

        assertEquals(1, asked(registry).size());
    }

    /** The parts in the order of their write: a layer, a config, a platform, the index, the tag. */
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4})
    void aPartThatIsNotKeptFailsTheTest(int part) throws IOException {
        try (KeepingRegistry keeping = new KeepingRegistry()) {
            keeping.forgets = part;

            assertEquals(ImageStoreFault.REFUSED_WRITE, fault(() -> store.test(login(keeping))));
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4})
    void aTestThatIsRefusedHalfwayLeavesNothing(int part) throws IOException {
        try (KeepingRegistry keeping = new KeepingRegistry()) {
            keeping.refuses = part;

            assertEquals(ImageStoreFault.REFUSED_WRITE, fault(() -> store.test(login(keeping))));
            store.close();

            assertEquals(part, keeping.written.size());
            assertEquals(Set.of(), keeping.kept.keySet());
        }
    }

    /** A proxy in front of a registry can report a failure of a write that went through. */
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4})
    void aPartThatIsKeptInAFailedWriteIsRemovedToo(int part) throws IOException {
        try (KeepingRegistry keeping = new KeepingRegistry()) {
            keeping.failsAfter = part;

            assertEquals(ImageStoreFault.UNREACHABLE, fault(() -> store.test(login(keeping))));
            store.close();

            assertEquals(part + 1, keeping.written.size());
            assertEquals(Set.of(), keeping.kept.keySet());
        }
    }

    /** Each request with a wrong login counts, and some registries lock the account after a few. */
    @Test
    void aRefusedLoginIsNotTriedAgainForADeletion() {
        registry.stubFor(any(anyUrl()).atPriority(HIGH)
                .willReturn(refusal(401).withHeader("WWW-Authenticate", "Basic realm=\"TEST\"")));

        assertEquals(ImageStoreFault.REFUSED_LOGIN, fault(() -> store.test(login())));
        store.close();

        // Without the login, and then with it.
        String begin = "POST " + REPOSITORY + "blobs/uploads/";
        assertEquals(List.of(begin, begin), asked(registry));
    }

    /** The login was good for the parts before, so what they left is removed. */
    @Test
    void aLoginThatIsRefusedLaterLeavesNothing() throws IOException {
        try (KeepingRegistry keeping = new KeepingRegistry()) {
            keeping.refuses = 2;
            keeping.refusal = 401;

            assertEquals(ImageStoreFault.REFUSED_LOGIN, fault(() -> store.test(login(keeping))));
            store.close();

            assertEquals(2, keeping.written.size());
            assertEquals(Set.of(), keeping.kept.keySet());
        }
    }

    @Test
    void aFailedDeletionDoesNotStopTheNextOne() throws IOException {
        try (KeepingRegistry keeping = new KeepingRegistry()) {
            keeping.cutsNextDeletion = true;

            store.test(login(keeping));
            store.close();

            // The tag is the first to go, and its deletion failed.
            assertEquals(Set.of(keeping.written.getLast()), keeping.kept.keySet());
        }
    }

    /**
     * A caller gives the test a limit. A result that waited for the deletions could come after it, and a good login would
     * be reported as a time-out. Here no deletion ends before the result is there.
     */
    @Test
    void theResultDoesNotWaitForTheDeletions() throws IOException {
        try (KeepingRegistry keeping = new KeepingRegistry()) {
            keeping.deletionsMayGo = new CountDownLatch(1);

            store.test(login(keeping));
            keeping.deletionsMayGo.countDown();
            store.close();

            assertEquals(Set.of(), keeping.kept.keySet());
        }
    }

    @Test
    void aDeletionThatNeverEndsHoldsTheCloseForAShortTimeOnly() throws IOException {
        try (KeepingRegistry keeping = new KeepingRegistry()) {
            keeping.deletionsMayGo = new CountDownLatch(1);
            long begin = System.nanoTime();

            store.test(login(keeping));
            store.close();

            assertTrue(Duration.ofNanos(System.nanoTime() - begin).toSeconds() < 15);
            assertEquals(5, keeping.kept.size());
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
