package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.work.CheckImage;
import dev.codespire.imagestore.ComposedImage;
import dev.codespire.imagestore.ImageStoreException;
import dev.codespire.imagestore.RegistryLogin;
import dev.codespire.runtime.ImagePull;
import dev.codespire.runtime.LocalImages;
import dev.codespire.runtime.RegistryCredential;
import dev.codespire.runtime.RunRuntime;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.time.Duration;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.function.BooleanSupplier;

/**
 * Gives each check of a verify the image it runs in, before this attempt has a container or a pod. A check with tools gets an image
 * that is made from the parts its approval named, in the selected registry or in this worker's own Docker daemon. A check
 * never runs in the agent image in place of its own: when an image cannot be made, no check of the verify runs. A pull
 * from the registry comes later, just before its check, when earlier checks may have run. When the time limit of the
 * verify ends first, the verify timed out, and no image is called unavailable.
 *
 * <p>Two workers can make one image at the same time. Both write the same bytes, so neither waits for the other.
 *
 * <p>After this, a check has the name of an image and nothing that tells where the image came from.
 */
@ApplicationScoped
public class CheckImages {

    private static final Logger LOG = Logger.getLogger(CheckImages.class);

    @Inject
    RunRuntime runtime;

    @Inject
    CheckImageStore store;

    @Inject
    CheckRegistries registries;

    /**
     * @param images one for each check, in order
     * @param pull   the login for the images with tools, and for no agent image; null when no registry has them
     */
    record Resolved(List<String> images, ImagePull pull) {

        Resolved {
            images = List.copyOf(images);
        }

        /** Every check in the agent image of the build, which is right only when none has tools. */
        static Resolved agentOnly(RunCommand.VerifyWork command, String agentImage) {
            if (command.hasTools()) {
                throw new IllegalArgumentException("a check with tools never runs in the agent image");
            }
            return new Resolved(Collections.nCopies(command.commands().size(), agentImage), null);
        }

        /** Without the login, and without an image: its name has the address of the registry. */
        @Override
        public String toString() {
            return "Resolved[" + images.size() + " images]";
        }
    }

    /**
     * Takes at most the whole time limit of the verify. Nothing of the database is locked meanwhile.
     *
     * @param agentImage  the image of a check without tools
     * @param mayContinue asked each second; false ends the work
     * @throws NoCheckImages when a check cannot have its image
     */
    Resolved resolve(RunCommand.VerifyWork command, String agentImage, BooleanSupplier mayContinue) {
        if (!command.hasTools()) {
            return Resolved.agentOnly(command, agentImage);
        }
        Optional<RegistryLogin> login = registries.open(command);
        Optional<LocalImages> local = runtime.localImages();
        if (login.isEmpty() && local.isEmpty()) {
            LOG.warnf("verify %s for %s: its checks have tools, and there is no image registry for their images",
                    command.attemptId(), command.runId());
            throw new NoCheckImages(NoCheckImages.Why.UNAVAILABLE);
        }
        Duration limit = Duration.ofSeconds(command.limitSeconds());
        // The clock of the whole verify runs out first, so a slow load has no end of its own.
        Maker maker = login.<Maker>map(own -> image -> store.save(image, own))
                .orElseGet(() -> image -> loaded(image, local.orElseThrow(), limit));
        Map<String, String> made = watched(command, maker, mayContinue);
        List<String> images = command.images().stream()
                .map(image -> image.isAgent() ? agentImage : made.get(image.key())).toList();
        return new Resolved(images, login.map(own -> pullWith(own, made.values())).orElse(null));
    }

    /** Puts an image where the runtime can take it, and gives the name to run it by. */
    @FunctionalInterface
    private interface Maker {

        String keep(ComposedImage image);
    }

    private Map<String, String> watched(RunCommand.VerifyWork command, Maker maker, BooleanSupplier mayContinue) {
        try {
            return WatchedWork.run(() -> made(command.images(), maker), Duration.ofSeconds(command.limitSeconds()),
                    mayContinue);
        } catch (ExecutionException failed) {
            LOG.warnf("verify %s for %s: the image of a check could not be made (%s)", command.attemptId(), command.runId(),
                    nameOf(failed.getCause()));
            throw new NoCheckImages(NoCheckImages.Why.UNAVAILABLE);
        }
    }

    /** By key: checks with the same tools have one image. */
    private Map<String, String> made(List<CheckImage> images, Maker maker) {
        Map<String, String> made = new HashMap<>();
        for (CheckImage image : images) {
            if (!image.isAgent()) {
                made.computeIfAbsent(image.key(), key -> maker.keep(store.compose(image)));
            }
        }
        return made;
    }

    /** An image that is here is used only when it is this very one: anybody can give a name to another image. */
    private String loaded(ComposedImage image, LocalImages local, Duration limit) {
        CheckImageStore.DaemonPlatform platform = new CheckImageStore.DaemonPlatform(local.os(), local.arch());
        String name = image.localName();
        Optional<String> here = local.find(name).filter(id -> image.isLoadedAs(id, platform.os(), platform.arch()));
        if (here.isPresent()) {
            return here.orElseThrow();
        }
        String id = local.load(name, out -> store.writeArchive(image, platform, out), limit);
        if (!image.isLoadedAs(id, platform.os(), platform.arch())) {
            throw new AnotherImageException();
        }
        return id;
    }

    /** The name was given to another image right after the load, or the daemon names images in a way that is not known. */
    private static final class AnotherImageException extends RuntimeException {

        private static final long serialVersionUID = 1L;
    }

    private static ImagePull pullWith(RegistryLogin login, Collection<String> made) {
        return new ImagePull(new RegistryCredential(login.address().host(), login.username(), login.secret()), Set.copyOf(made));
    }

    /** One name of a fixed list or a class: the text of a failure can hold an address or an answer. */
    private static String nameOf(Throwable failure) {
        return failure instanceof ImageStoreException known ? known.fault().name() : failure.getClass().getSimpleName();
    }
}
