package dev.codespire.orchestrator.buildstore;

import dev.codespire.objectstore.HostLookup;
import dev.codespire.objectstore.InvalidStoreException;
import dev.codespire.objectstore.StoreAddressCheck;
import dev.codespire.objectstore.StoreFault;
import dev.codespire.objectstore.StoreKeys;
import dev.codespire.objectstore.StoreLocation;
import dev.codespire.objectstore.StoreProbe;
import dev.codespire.orchestrator.buildstore.BuildStoreSettings.Shown;
import dev.codespire.orchestrator.buildstore.BuildStoreSettings.ShownPlace;
import dev.codespire.orchestrator.buildstore.BuildStoreSettings.StaleSettingException;
import dev.codespire.orchestrator.buildstore.BuildStoreSettings.StoreInUseException;
import dev.codespire.orchestrator.buildstore.BuildStoreSettings.StoreRequest;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.jboss.logging.Logger;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Settings → General → Build storage. Admin only, reads included. No answer holds the secret key, and of the access key
 * only the last four characters.
 */
@Path("/api/settings/build-store")
@RolesAllowed("spire-admin")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class BuildStoreResource {

    private static final Logger LOG = Logger.getLogger(BuildStoreResource.class);

    static final String DISK = "DISK";

    static final String S3 = "S3";

    private static final String REVISION_MISSING = "revision is required: send the one that you read";

    private static final int SHOWN_CHARACTERS = 4;

    /** Below this length four characters would be half of the key or more, so none are shown. */
    private static final int SHORTEST_SHOWN_KEY = 8;

    private final StoreAddressCheck addressCheck = new StoreAddressCheck(HostLookup.SYSTEM);

    @Inject
    BuildStoreSettings settings;

    @Inject
    BuildStoreBroadcast broadcast;

    /**
     * The setting. On disk only {@code kind}, {@code revision} and {@code earlier} say something.
     *
     * @param accessKeyEnd the last four characters, or null when the key is short or cannot be read
     * @param secretSet    whether the saved keys can be read
     * @param revision     send it back with a save
     * @param earlier      the places that were selected before, which are kept with their keys
     */
    public record BuildStoreView(String kind, String endpoint, String region, String bucket, String path,
                                 Boolean pathStyle, String accessKeyEnd, boolean secretSet, int revision,
                                 List<EarlierPlace> earlier) {
    }

    /**
     * What tells an admin which saved keys a place would use, and whether it can be deleted. The two key fields are as in
     * {@link BuildStoreView}.
     *
     * @param waitingBuilds builds of work items that have not ended; the place cannot be deleted while there is one
     * @param newestKeptAt  when the last build that was ever kept there finished, or null
     * @param newestSentAt  when the last run that may have left an object there finished or ended, or null when none did. It
     *                      can be set while {@code newestKeptAt} is null: an upload that was not confirmed is not recorded
     */
    public record EarlierPlace(UUID id, String endpoint, String bucket, String path, boolean pathStyle, String accessKeyEnd,
                               boolean secretSet, int waitingBuilds, Instant newestKeptAt, Instant newestSentAt) {
    }

    /**
     * What the form sends. Both keys empty means the saved ones.
     *
     * @param kind     {@value #DISK} or {@value #S3}; a test takes only {@value #S3}
     * @param revision the one that was read; a test needs it only for the saved keys
     */
    public record BuildStoreInput(String kind, String endpoint, String region, String bucket, String path,
                                  Boolean pathStyle, String accessKey, String secretKey, Integer revision) {

        @Override
        public String toString() {
            return "BuildStoreInput[kind=" + kind + ", revision=" + revision + "]";
        }
    }

    /** {@code cause} is a {@link StoreFault#wireName}, or null when the test passed. */
    public record TestResult(boolean ok, String cause) {
    }

    @GET
    public BuildStoreView get() {
        return view(settings.shown());
    }

    @PUT
    public BuildStoreView save(BuildStoreInput in) {
        if (in == null || in.revision() == null) {
            throw refusal(Response.Status.BAD_REQUEST, REVISION_MISSING);
        }
        Shown saved = refusing(() -> DISK.equals(in.kind()) ? useDisk(in.revision()) : useStore(in));
        broadcast.send(); // After the commit.
        return view(saved);
    }

    /** Deletes an earlier place and its keys. Its objects stay in the bucket. */
    @DELETE
    @Path("/{id}")
    @Consumes(MediaType.WILDCARD)
    public BuildStoreView delete(@PathParam("id") UUID id) {
        Shown left = refusing(() -> settings.delete(id)).orElseThrow(
                () -> refusal(Response.Status.NOT_FOUND, "There is no such build store. Somebody may have deleted it."));
        LOG.infof("Deleted build store %s and its keys", id);
        broadcast.send();
        return view(left);
    }

    /** Tries the values of the form. It changes nothing that is saved. */
    @POST
    @Path("/test")
    public TestResult test(BuildStoreInput in) {
        Optional<StoreFault> fault = refusing(() -> StoreProbe.run(settings.connection(testRequest(in))));
        LOG.infof("The build storage test ended: %s", fault.map(StoreFault::wireName).orElse("ok"));
        return new TestResult(fault.isEmpty(), fault.map(StoreFault::wireName).orElse(null));
    }

    private Shown useDisk(int seenRevision) {
        Shown saved = settings.useDisk(seenRevision);
        LOG.info("Selected disk for finished builds");
        return saved;
    }

    private Shown useStore(BuildStoreInput in) {
        StoreRequest request = request(in);
        addressCheck.requireAllowed(request.location());
        Shown saved = settings.useStore(request);
        LOG.infof("Selected build store %s for copies of finished builds; each build also stays on its disk",
                saved.selected().id());
        return saved;
    }

    private static StoreRequest testRequest(BuildStoreInput in) {
        StoreRequest request = request(in);
        if (request.typedKeys() == null && request.seenRevision() == null) {
            throw new InvalidStoreException(REVISION_MISSING);
        }
        return request;
    }

    private static StoreRequest request(BuildStoreInput in) {
        return new StoreRequest(in == null ? null : in.revision(), location(in), typedKeys(in));
    }

    private static StoreLocation location(BuildStoreInput in) {
        if (in == null || !S3.equals(in.kind())) {
            throw new InvalidStoreException("kind must be " + DISK + " or " + S3 + ", and only " + S3
                    + " can be tested");
        }
        if (in.pathStyle() == null) {
            throw new InvalidStoreException("pathStyle is required");
        }
        return new StoreLocation(in.endpoint(), in.region(), in.bucket(), in.path(), in.pathStyle());
    }

    /** Null for the saved keys. A key belongs to its pair, so one new key with one saved key is refused. */
    private static StoreKeys typedKeys(BuildStoreInput in) {
        boolean hasAccessKey = in.accessKey() != null && !in.accessKey().isBlank();
        boolean hasSecretKey = in.secretKey() != null && !in.secretKey().isBlank();
        if (hasAccessKey != hasSecretKey) {
            throw new InvalidStoreException("Enter both keys, or leave both empty to use the saved ones.");
        }
        return hasAccessKey ? new StoreKeys(in.accessKey(), in.secretKey()) : null;
    }

    private static BuildStoreView view(Shown shown) {
        List<EarlierPlace> earlier = shown.earlier().stream().map(BuildStoreResource::earlierPlace).toList();
        ShownPlace place = shown.selected();
        if (place == null) {
            return new BuildStoreView(DISK, null, null, null, null, null, null, false, shown.revision(), earlier);
        }
        StoreLocation location = place.location();
        return new BuildStoreView(S3, location.endpoint(), location.region(), location.bucket(), location.pathPrefix(),
                location.pathStyle(), endOf(place.accessKey()), place.accessKey() != null, shown.revision(), earlier);
    }

    private static EarlierPlace earlierPlace(ShownPlace place) {
        StoreLocation location = place.location();
        return new EarlierPlace(place.id(), location.endpoint(), location.bucket(), location.pathPrefix(),
                location.pathStyle(), endOf(place.accessKey()), place.accessKey() != null, place.use().waiting(),
                place.use().newestKeptAt(), place.use().newestSentAt());
    }

    private static String endOf(String accessKey) {
        return accessKey == null || accessKey.length() < SHORTEST_SHOWN_KEY ? null
                : accessKey.substring(accessKey.length() - SHOWN_CHARACTERS);
    }

    private static <T> T refusing(Supplier<T> work) {
        try {
            return work.get();
        } catch (InvalidStoreException invalid) {
            throw refusal(Response.Status.BAD_REQUEST, invalid.getMessage());
        } catch (StaleSettingException | StoreInUseException conflict) {
            throw refusal(Response.Status.CONFLICT, conflict.getMessage());
        }
    }

    private static ClientErrorException refusal(Response.Status status, String message) {
        return new ClientErrorException(
                Response.status(status).type(MediaType.TEXT_PLAIN).entity(message).build());
    }
}
