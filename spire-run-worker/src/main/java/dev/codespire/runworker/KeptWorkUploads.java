package dev.codespire.runworker;

import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.store.HeldIn;
import dev.codespire.objectstore.SignedLink;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.secrets.WithoutText;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.BooleanSupplier;
import org.jboss.logging.Logger;

/**
 * Sends a finished build to its build store, asks the store whether it is there, and says where the build is kept. The
 * gate of a unit sends it itself where it runs after the agent; else the arm is asked for a container that does. It never
 * fails a build: one that is not in the store stays on the disk, and the ready says why.
 */
@ApplicationScoped
public class KeptWorkUploads {

    private static final Logger LOG = Logger.getLogger(KeptWorkUploads.class);

    /** Longer than an upload may take, and no longer: whoever has the link can write the object. */
    private static final Duration LINK_LIFE = Duration.ofMinutes(30);

    /** The clocks of a store and of the database differ, and an upload that began in time ends later. It has no upper limit. */
    private static final Duration LINK_MARGIN = Duration.ofMinutes(15);

    /** A container says that it sent the build, and the store did not say that it has it. */
    static final String NOT_CONFIRMED = "not_confirmed";

    /** The gate named no bundle that rebuilds the build alone, so none may be the only one that is kept. */
    static final String NOT_PROVED = "bundle_not_proved";

    /** The store has an object of another size. */
    static final String WRONG_SIZE = "wrong_size";

    @Inject
    HeldObjects objects;

    @Inject
    BuildStoreCalls calls;

    @Inject
    EnterpriseEnvironmentConfig enterprise;

    /** How long a second and a third question wait. Not final: a test does not wait. */
    Duration pause = StoredBuilds.QUESTION_PAUSE;

    /**
     * A finished build that has work to keep.
     *
     * @param seen        what the unit's own containers already said about its bundle and an upload
     * @param isAbandoned whether the worker stops and leaves this build as it is
     */
    record Kept(RunHandle handle, RunResult.RunWorkReady ready, StoreReport seen, BooleanSupplier isAbandoned) {
    }

    /**
     * A gate that is about to start.
     *
     * @param life how long it may run: whoever has the link can write the object for that long
     */
    record Gate(String runId, Duration life) {
    }

    /**
     * What a gate gets so that it sends the build itself: the link and the key, which are scrubbed from the log from here on.
     * Never throws. Empty when it cannot be made, and then {@code seen} says so.
     */
    Map<String, String> forGate(Gate gate, StoreReport seen) {
        try {
            Optional<HeldObject> object = objects.find(gate.runId());
            if (object.isPresent()) {
                Map<String, String> environment = environmentOf(object.orElseThrow(), gate.life());
                StoreSecrets.register(gate.runId(), environment);
                seen.linkGiven();
                return environment;
            }
        } catch (RuntimeException failure) {
            LOG.warnf(WithoutText.of(failure), "run %s: no link to the build store could be made (%s); its finished build"
                    + " stays on the disk", gate.runId(), BuildStoreCalls.nameOf(failure));
        }
        seen.notSent(HeldIn.UNREADABLE);
        return Map.of();
    }

    /**
     * How long after its confirmation an upload with the link that wrote an object can still start, with the margin. Every
     * such link is made before the confirmation, and none after it.
     *
     * @param gateLife how long a gate may run
     */
    static Duration linkLifeAfterConfirmation(Duration gateLife) {
        Duration longest = gateLife.compareTo(LINK_LIFE) > 0 ? gateLife : LINK_LIFE;
        return longest.plus(LINK_MARGIN);
    }

    HeldIn keep(PublicationRuntime runtime, Kept kept) {
        String runId = kept.ready().runId();
        try {
            Optional<HeldObject> object = objects.find(runId);
            if (object.isEmpty()) {
                return HeldIn.disk(HeldIn.UNREADABLE);
            }
            return whyNotSent(runtime, kept, object.orElseThrow()).map(HeldIn::disk)
                    .orElseGet(() -> confirmed(kept, object.orElseThrow()));
        } catch (RuntimeException failure) {
            LOG.warnf(WithoutText.of(failure), "run %s: its finished build was not sent to the build store, or that was not recorded"
                    + " (%s); it stays on the disk", runId, BuildStoreCalls.nameOf(failure));
            return HeldIn.disk(HeldIn.NO_REPORT);
        }
    }

    /** Empty when a container said that it sent the build. */
    private Optional<String> whyNotSent(PublicationRuntime runtime, Kept kept, HeldObject object) {
        StoreReport seen = kept.seen();
        if (!seen.isLinkGiven() && seen.bytes().isEmpty() && seen.failure().isEmpty()) {
            Optional<String> bundle = seen.bundleOf(kept.ready().head());
            if (bundle.isEmpty()) {
                return Optional.of(NOT_PROVED);
            }
            // The company's CA and proxy first, so that they can replace nothing that the upload is told.
            Map<String, String> environment = new HashMap<>(enterprise.environment().environment());
            environment.putAll(environmentOf(object, LINK_LIFE));
            environment.put("SPIRE_STORE_BUNDLE", bundle.orElseThrow());
            environment.put("SPIRE_BUNDLE_MAX_BYTES", Long.toString(RunUnitBuilder.BUNDLE_MAX_BYTES));
            if (!isTried(runtime, kept, Map.copyOf(environment))) {
                return Optional.of(HeldIn.NOT_SUPPORTED);
            }
        }
        return seen.bytes().isPresent() ? Optional.empty() : Optional.of(seen.failure().orElse(HeldIn.NO_REPORT));
    }

    /** A container's word is no proof, so the store itself is asked. The row is written before anybody is told. */
    private HeldIn confirmed(Kept kept, HeldObject object) {
        long sent = kept.seen().bytes().orElseThrow();
        OptionalLong there = sizeInStore(kept, object);
        if (there.isPresent() && there.getAsLong() != sent) {
            return HeldIn.disk(WRONG_SIZE);
        }
        return there.isPresent() && objects.stored(object.runId(), sent) ? HeldIn.store(object.storeId())
                : HeldIn.disk(NOT_CONFIRMED);
    }

    /** Empty when the store has no such object, and when it gave no answer three times. */
    private OptionalLong sizeInStore(Kept kept, HeldObject object) {
        for (int tried = 1; tried <= StoredBuilds.TRIES; tried++) {
            try {
                return WorkerStopped.after(kept.isAbandoned(), () -> calls.size(object.storeId(), object.name()));
            } catch (RuntimeException noAnswer) {
                LOG.warnf(WithoutText.of(noAnswer), "run %s: the build store did not say whether it has this build (%s),"
                        + " question %d of %d", object.runId(), BuildStoreCalls.nameOf(noAnswer), tried, StoredBuilds.TRIES);
            }
            if (tried < StoredBuilds.TRIES && !StoredBuilds.isRested(pause)) {
                break;
            }
        }
        return OptionalLong.empty();
    }

    /** @return false when the arm has no way to send a build */
    private boolean isTried(PublicationRuntime runtime, Kept kept, Map<String, String> environment) {
        String runId = kept.ready().runId();
        StoreSecrets.register(runId, environment);
        boolean isTried = runtime.storeKeptWork(kept.handle(), environment, kept.seen()::accept);
        if (!isTried) {
            LiveSecrets.forget(runId + LiveSecrets.STORE); // No container was told them.
        }
        WorkerStopped.check(kept.isAbandoned()); // The upload can take minutes, and a stop cuts the wait for it.
        return isTried;
    }

    /** What a container that sends a build must have, whoever starts it. */
    private Map<String, String> environmentOf(HeldObject object, Duration life) {
        SignedLink link = calls.writeLink(object.storeId(), object.name(), life);
        return Map.of(StoreSecrets.PUT_LINK, link.uri().toString(), StoreSecrets.KEY, object.dataKey(),
                StoreSecrets.RUN, object.runId());
    }
}
