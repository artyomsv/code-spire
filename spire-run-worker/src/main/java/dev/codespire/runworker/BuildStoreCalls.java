package dev.codespire.runworker;

import dev.codespire.encryption.KeptWorkCipher;
import dev.codespire.objectstore.ObjectStore;
import dev.codespire.objectstore.ObjectStoreException;
import dev.codespire.objectstore.SignedLink;
import dev.codespire.objectstore.StoreConnection;
import dev.codespire.objectstore.StoreFault;
import dev.codespire.secrets.WithoutText;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Duration;
import java.util.OptionalLong;
import java.util.UUID;
import org.jboss.logging.Logger;

/** The calls of this worker to a build store. Each one has a time limit: the client's own, or a longer one for a whole read. */
@ApplicationScoped
public class BuildStoreCalls {

    private static final Logger LOG = Logger.getLogger(BuildStoreCalls.class);

    /** Enough for a build of the largest size at 5 MB a second. The disk of one that takes longer stays. */
    private static final Duration WHOLE_READ_LIMIT = Duration.ofSeconds(60);

    @Inject
    BuildStores stores;

    /**
     * Whether the object is there. Everything that is not a clear answer is {@link StoreAnswer#NO_ANSWER}: a refused key
     * and a store that is down say nothing about the build. Never throws.
     */
    StoreAnswer ask(UUID storeId, String name) {
        try {
            return size(storeId, name).isPresent() ? StoreAnswer.THERE : StoreAnswer.MISSING;
        } catch (RuntimeException failure) {
            LOG.warnf(WithoutText.of(failure), "build store %s: it did not say whether a build is there (%s)", storeId,
                    nameOf(failure));
            return StoreAnswer.NO_ANSWER;
        }
    }

    /**
     * The size of the object in the store, empty when the store says that there is none.
     *
     * @throws RuntimeException when the store gave no answer; it holds no address and no key
     */
    OptionalLong size(UUID storeId, String name) {
        try (ObjectStore store = open(storeId)) {
            return store.size(name);
        }
    }

    /**
     * Whether calls to this store are not encrypted, so that somebody on the way could read a signed link and use it.
     *
     * @throws RuntimeException when this worker does not know the store
     */
    boolean isPlain(UUID storeId) {
        return connectionOf(storeId).location().isPlainHttp();
    }

    /**
     * Reads the whole object and opens it with the key of its build, and keeps nothing of it.
     *
     * @return false when there is no object, when a byte of it is not what the gate sent, or when it ends too early
     * @throws RuntimeException when the store gave no answer; it holds no address and no key
     */
    boolean opens(HeldObject object) {
        KeptWorkCipher cipher = new KeptWorkCipher(object.dataKey(), object.runId());
        try (ObjectStore store = open(object.storeId())) {
            return store.read(object.name(), WHOLE_READ_LIMIT, sealed -> isOpened(cipher, sealed)).orElse(false);
        }
    }

    private static boolean isOpened(KeptWorkCipher cipher, InputStream sealed) {
        try {
            cipher.open(sealed, OutputStream.nullOutputStream(), RunUnitBuilder.BUNDLE_MAX_BYTES);
            return true;
        } catch (IOException otherContentOrCut) {
            return false; // The cipher does not say which. A read that took too long fails outside, with its own name.
        }
    }

    /**
     * Deletes an object. One that is not there, or whose bucket is not there, counts as deleted.
     *
     * @throws RuntimeException when nobody knows whether it is gone; it holds no address and no key
     */
    void delete(UUID storeId, String name) {
        try (ObjectStore store = open(storeId)) {
            store.delete(name);
        } catch (ObjectStoreException failure) {
            if (failure.fault() != StoreFault.NO_SUCH_BUCKET) {
                throw failure;
            }
        }
    }

    /** A link that writes this one object. It is a secret. */
    SignedLink writeLink(UUID storeId, String name, Duration life) {
        try (ObjectStore store = open(storeId)) {
            return store.signedPut(name, life);
        }
    }

    /** A link that reads this one object. It is a secret. */
    SignedLink readLink(UUID storeId, String name, Duration life) {
        try (ObjectStore store = open(storeId)) {
            return store.signedGet(name, life);
        }
    }

    private ObjectStore open(UUID storeId) {
        return ObjectStore.open(connectionOf(storeId));
    }

    private StoreConnection connectionOf(UUID storeId) {
        return stores.find(storeId)
                .orElseThrow(() -> new IllegalStateException("this worker does not know the build store " + storeId));
    }

    /** A name from a fixed list, or a class: never the text of a failure. */
    static String nameOf(RuntimeException failure) {
        return failure instanceof ObjectStoreException named ? named.fault().wireName() : failure.getClass().getSimpleName();
    }
}
