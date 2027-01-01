package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.image.SealedImageRegistry;
import dev.codespire.contract.work.CheckImage;
import dev.codespire.imagestore.ImageStoreException;
import dev.codespire.imagestore.ImageStoreFault;
import dev.codespire.runtime.ImagePull;
import dev.codespire.runtime.RegistryCredential;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which image each check gets, and that it gets none rather than the wrong one. */
class CheckImagesTest extends CheckImagesCase {

    private CheckImages.Resolved resolve(RunCommand.VerifyWork asked) {
        return images.resolve(asked, AGENT, GO_ON);
    }

    @Test
    void aCheckWithoutToolsUsesTheAgentImage() {
        assertEquals(new CheckImages.Resolved(List.of(AGENT, AGENT), null),
                resolve(checks(CheckImage.AGENT, CheckImage.AGENT).withRegistry(sealed(command.runId()))));
        assertEquals(List.of(), store.composed, "nothing is made for it");

        assertEquals(List.of(AGENT, idOf(JDK), AGENT), resolve(checks(CheckImage.AGENT, JDK, CheckImage.AGENT)).images());
    }

    @Test
    void twoChecksWithTheSameToolsMakeOneImage() {
        CheckImages.Resolved resolved = resolve(checks(JDK, NODE, JDK));

        assertEquals(List.of(idOf(JDK), idOf(NODE), idOf(JDK)), resolved.images());
        assertEquals(List.of(JDK, NODE), store.composed);
        assertEquals(2, daemon.loads.size());
    }

    @Test
    void withARegistryTheImageIsSavedThereOnBothRuntimes() {
        RunCommand.VerifyWork check = checks(JDK).withRegistry(sealed(command.runId()));
        CheckImages.Resolved expected = new CheckImages.Resolved(List.of(savedAs(JDK)),
                new ImagePull(new RegistryCredential(HOST, "TEST-robot", SECRET), Set.of(savedAs(JDK))));

        assertEquals(expected, resolve(check), "an arm with images of its own");
        local = null;
        assertEquals(expected, resolve(check), "an arm without them");

        assertEquals(List.of(JDK.key(), JDK.key()), store.saved);
        assertEquals(List.of(), daemon.loads, "a registry that is selected is used");
    }

    /** The agent image can be on the same registry, under an account that the saved login cannot read. */
    @Test
    void theLoginIsForTheImagesThatWereMadeAndNotForTheAgentImage() {
        CheckImages.Resolved resolved = resolve(checks(CheckImage.AGENT, JDK).withRegistry(sealed(command.runId())));

        assertEquals(List.of(AGENT, savedAs(JDK)), resolved.images());
        assertEquals(Set.of(savedAs(JDK)), resolved.pull().images());
    }

    @Test
    void withoutARegistryDockerLoadsItAndKubernetesIsUnavailable() {
        CheckImages.Resolved loaded = resolve(checks(JDK));
        assertEquals(List.of(idOf(JDK)), loaded.images());
        assertNull(loaded.pull());

        local = null;
        assertEquals(NoCheckImages.Why.UNAVAILABLE, refusalOf(command));
    }

    @Test
    void anImageThatIsHereIsNotLoadedAgain() {
        resolve(checks(JDK));
        resolve(checks(JDK));

        assertEquals(1, daemon.loads.size());
    }

    /** Anybody with the daemon can give the name to another image, and a check must not run in that one. */
    @Test
    void anotherImageUnderTheNameIsNotUsed() {
        daemon.names.put("spire-check:" + JDK.key().substring(0, 40), digest("TEST-another-image"));

        assertEquals(List.of(idOf(JDK)), resolve(checks(JDK)).images());
        assertEquals(1, daemon.loads.size());
    }

    @Test
    void aNameThatIsAnotherImageRightAfterTheLoadIsUnavailable() {
        daemon.renamedTo = digest("TEST-another-image");

        assertEquals(NoCheckImages.Why.UNAVAILABLE, refusalOf(checks(JDK)));
    }

    /** The operator selected the registry, so a fault of it is said and not hidden by another way. */
    @Test
    void aRegistryThatRefusesIsNotPassedBy() {
        store.saveFails = new ImageStoreException(ImageStoreFault.REFUSED_WRITE);

        assertEquals(NoCheckImages.Why.UNAVAILABLE, refusalOf(checks(JDK).withRegistry(sealed(command.runId()))));
        assertEquals(List.of(), daemon.loads);
    }

    /** The registry is a place for the same bytes, so an arm that has its own place does without it, and the log says so. */
    @Test
    void aLoginThatCannotBeOpenedIsNoRegistry() {
        RunCommand.VerifyWork check = checks(JDK).withRegistry(sealed("TEST-another-run"));

        String logged = LoggedText.of(CheckRegistries.class, () ->
                assertEquals(new CheckImages.Resolved(List.of(idOf(JDK)), null), resolve(check)));

        assertTrue(logged.contains("could not be opened"), logged);
        local = null;
        assertEquals(NoCheckImages.Why.UNAVAILABLE, refusalOf(check));
    }

    /** The outside is not encrypted. Somebody can put it around the connection of another registry. */
    @Test
    void aMessageThatNamesAnotherRegistryIsNotOpened() {
        SealedImageRegistry real = sealed(command.runId());

        assertTrue(images.registries.open(command.withRegistry(real)).isPresent());
        assertTrue(images.registries.open(command.withRegistry(
                new SealedImageRegistry(UUID.randomUUID(), real.revision(), real.connection()))).isEmpty());
        assertTrue(images.registries.open(command.withRegistry(
                new SealedImageRegistry(real.id(), real.revision() + 1, real.connection()))).isEmpty());
    }

    @Test
    void theLogFilterHasTheLoginBeforeTheFirstCallAndUntilTheCheckEnds() {
        String[] duringTheCall = new String[1];
        store.duringCompose = () -> duringTheCall[0] = LiveSecrets.clean("login " + SECRET);

        resolve(checks(JDK).withRegistry(sealed(command.runId())));

        assertFalse(duringTheCall[0].contains(SECRET));
        LiveSecrets.forget(LiveSecrets.ofCheck(command));
        assertTrue(LiveSecrets.clean("login " + SECRET).contains(SECRET), "it is forgotten with the check");
    }

    @Test
    void theLogNamesTheFaultAndNothingOfTheRegistry() {
        store.saveFails = new ImageStoreException(ImageStoreFault.REFUSED_WRITE);
        RunCommand.VerifyWork check = checks(JDK).withRegistry(sealed(command.runId()));
        String known = LoggedText.of(CheckImages.class, () -> refusalOf(check));
        store.saveFails = new IllegalStateException("TEST-answer of " + HOST + " for " + SECRET);
        String unknown = LoggedText.of(CheckImages.class, () -> refusalOf(check));

        assertTrue(known.contains("REFUSED_WRITE"), known);
        assertTrue(unknown.contains("IllegalStateException"), unknown);
        for (String text : List.of(HOST, SECRET, "TEST-answer")) {
            assertFalse((known + unknown).contains(text), text);
        }
    }

    @Test
    void theTextFormHoldsNoLoginAndNoAddress() {
        String text = resolve(checks(JDK).withRegistry(sealed(command.runId()))).toString();

        assertFalse(text.contains(SECRET), text);
        assertFalse(text.contains(HOST), text);
    }

    @Test
    void aCheckWithToolsIsNeverGivenTheAgentImage() {
        assertThrows(IllegalArgumentException.class, () -> CheckImages.Resolved.agentOnly(checks(JDK), AGENT));
    }

    /** A registry that never answers would hold a slot of the worker for ever. */
    @Test
    @Timeout(20)
    void theTimeLimitOfTheVerifyEndsTheWork() {
        CountDownLatch never = new CountDownLatch(1);
        store.duringCompose = () -> HeldBuildFixture.await(never);

        assertEquals(NoCheckImages.Why.OUT_OF_TIME, refusalOf(checksWithin(1, JDK)));
    }

    @Test
    void aLoadHasTheTimeLimitOfTheVerify() {
        resolve(checks(JDK));

        assertEquals(Duration.ofSeconds(60), daemon.limit);
    }

    /** The question reaches the work while an image is made, not only before it. */
    @Test
    void aStopEndsTheWork() {
        CountDownLatch never = new CountDownLatch(1);
        store.duringCompose = () -> HeldBuildFixture.await(never);

        NoCheckImages ended = assertThrows(NoCheckImages.class, () -> images.resolve(checks(JDK), AGENT, () -> false));

        assertEquals(NoCheckImages.Why.NOT_WANTED, ended.why());
    }
}
