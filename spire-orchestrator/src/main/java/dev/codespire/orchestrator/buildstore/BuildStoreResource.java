package dev.codespire.orchestrator.buildstore;

import dev.codespire.objectstore.HostLookup;
import dev.codespire.objectstore.InvalidStoreException;
import dev.codespire.objectstore.StoreAddressCheck;
import dev.codespire.objectstore.StoreFault;
import dev.codespire.objectstore.StoreKeys;
import dev.codespire.objectstore.StoreLocation;
import dev.codespire.objectstore.StoreProbe;
import dev.codespire.orchestrator.buildstore.BuildStoreRows.Setting;
import dev.codespire.orchestrator.buildstore.BuildStoreSettings.Shown;
import dev.codespire.orchestrator.buildstore.BuildStoreSettings.StaleSettingException;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.jboss.logging.Logger;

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

    private static final int SHOWN_CHARACTERS = 4;

    /** Below this length four characters would be half of the key or more, so none are shown. */
    private static final int SHORTEST_SHOWN_KEY = 8;

    private final StoreAddressCheck addressCheck = new StoreAddressCheck(HostLookup.SYSTEM);

    @Inject
    BuildStoreSettings settings;

    /**
     * The setting. On disk only {@code kind}, {@code revision} and {@code retired} say something.
     *
     * @param accessKeyEnd the last four characters, or null when the key is short or cannot be read
     * @param secretSet    whether there are saved keys that can be used
     * @param revision     send it back with a save
     * @param retired      how many earlier places are kept with their keys
     */
    public record BuildStoreView(String kind, String endpoint, String region, String bucket, String path,
                                 Boolean pathStyle, String accessKeyEnd, boolean secretSet, int revision, int retired) {
    }

    /**
     * What the form sends. Both keys empty means the saved ones.
     *
     * @param kind {@value #DISK} or {@value #S3}; a test takes only {@value #S3}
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
            throw refusal(Response.Status.BAD_REQUEST, "revision is required: send the one that you read");
        }
        if (DISK.equals(in.kind())) {
            refusing(() -> useDisk(in.revision()));
        } else {
            refusing(() -> useStore(in));
        }
        return get();
    }

    /** Tries the values of the form. It changes nothing that is saved. */
    @POST
    @Path("/test")
    public TestResult test(BuildStoreInput in) {
        Optional<StoreFault> fault = refusing(() -> StoreProbe.run(settings.connection(location(in), typedKeys(in))));
        LOG.infof("The build storage test ended: %s", fault.map(StoreFault::wireName).orElse("ok"));
        return new TestResult(fault.isEmpty(), fault.map(StoreFault::wireName).orElse(null));
    }

    private Void useDisk(int seenRevision) {
        settings.useDisk(seenRevision);
        LOG.info("Finished builds are now kept on disk");
        return null;
    }

    private UUID useStore(BuildStoreInput in) {
        StoreLocation location = location(in);
        addressCheck.requireAllowed(location);
        UUID store = settings.useStore(in.revision(), location, typedKeys(in));
        LOG.infof("Finished builds are now kept in build store %s", store);
        return store;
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

    /** A key belongs to its pair, so one new key with one saved key is refused. */
    private static Optional<StoreKeys> typedKeys(BuildStoreInput in) {
        boolean hasAccessKey = in.accessKey() != null && !in.accessKey().isBlank();
        boolean hasSecretKey = in.secretKey() != null && !in.secretKey().isBlank();
        if (hasAccessKey != hasSecretKey) {
            throw new InvalidStoreException("Enter both keys, or leave both empty to use the saved ones.");
        }
        return hasAccessKey ? Optional.of(new StoreKeys(in.accessKey(), in.secretKey())) : Optional.empty();
    }

    private static BuildStoreView view(Shown shown) {
        Setting setting = shown.setting();
        if (setting.store().isEmpty()) {
            return new BuildStoreView(DISK, null, null, null, null, null, null, false, setting.revision(),
                    setting.retired());
        }
        StoreLocation location = setting.store().orElseThrow().location();
        return new BuildStoreView(S3, location.endpoint(), location.region(), location.bucket(), location.pathPrefix(),
                location.pathStyle(), shown.keys().map(BuildStoreResource::endOfAccessKey).orElse(null),
                shown.keys().isPresent(), setting.revision(), setting.retired());
    }

    private static String endOfAccessKey(StoreKeys keys) {
        String key = keys.accessKey();
        return key.length() < SHORTEST_SHOWN_KEY ? null : key.substring(key.length() - SHOWN_CHARACTERS);
    }

    private static <T> T refusing(Supplier<T> work) {
        try {
            return work.get();
        } catch (InvalidStoreException invalid) {
            throw refusal(Response.Status.BAD_REQUEST, invalid.getMessage());
        } catch (StaleSettingException stale) {
            throw refusal(Response.Status.CONFLICT, stale.getMessage());
        }
    }

    private static ClientErrorException refusal(Response.Status status, String message) {
        return new ClientErrorException(
                Response.status(status).type(MediaType.TEXT_PLAIN).entity(message).build());
    }
}
