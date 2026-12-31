package dev.codespire.orchestrator.imageregistry;

import dev.codespire.imagestore.ImageStoreFault;
import dev.codespire.imagestore.RegistryLogin;
import dev.codespire.orchestrator.imageregistry.ImageRegistries.Edit;
import dev.codespire.orchestrator.imageregistry.ImageRegistries.Shown;
import dev.codespire.orchestrator.security.OidcSubjects;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.jboss.logging.Logger;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Settings → Image registries. Admin only, reads included. No answer holds a secret. Each change answers with the whole
 * list, because a change of one row can change which other one is selected.
 */
@Path("/api/settings/image-registries")
@RolesAllowed({"spire-admin", "spire-viewer"})
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class ImageRegistryResource {

    private static final Logger LOG = Logger.getLogger(ImageRegistryResource.class);

    @Inject
    ImageRegistries registries;

    @Inject
    ImageRegistryTestCall testCall;

    @Inject
    SecurityIdentity identity;

    /**
     * @param address   the host, with a port when it has one
     * @param path      empty when images are at the top
     * @param secretSet false when the saved secret cannot be read or the saved address is not usable: type them again
     * @param selected  whether the app saves its images here
     * @param revision  send it back with an edit and with a delete
     */
    public record RegistryView(UUID id, String address, String path, String username, boolean secretSet, boolean selected,
                               long revision) {
    }

    /**
     * What the form sends.
     *
     * @param id       only for a test: the row whose saved secret may be used
     * @param secret   empty for the saved one
     * @param revision only for an edit: the one that was read
     */
    public record RegistryInput(UUID id, String address, String path, String username, String secret, Long revision) {

        @Override
        public String toString() {
            return "RegistryInput[id=" + id + ", revision=" + revision + "]";
        }
    }

    /** {@code cause} is the lower-case name of an {@link ImageStoreFault}, or null when the test passed. */
    public record TestResult(boolean ok, String cause) {
    }

    @GET
    public List<RegistryView> list() {
        return views(registries.shown());
    }

    @POST
    public List<RegistryView> add(RegistryInput in) {
        String actor = actor();
        List<Shown> saved = refusing(() -> registries.add(typed(in), actor));
        LOG.info("Added an image registry");
        return views(saved);
    }

    @PUT
    @Path("/{id}")
    public List<RegistryView> change(@PathParam("id") UUID id, RegistryInput in) {
        String actor = actor();
        List<Shown> saved = refusing(() -> registries.change(edit(id, in), actor));
        LOG.infof("Changed image registry %s", id);
        return views(saved);
    }

    @PUT
    @Path("/{id}/selected")
    @Consumes(MediaType.WILDCARD)
    public List<RegistryView> select(@PathParam("id") UUID id) {
        String actor = actor();
        List<Shown> saved = refusing(() -> registries.select(id, actor));
        LOG.infof("Selected image registry %s", id);
        return views(saved);
    }

    /** @param revision the one that the person saw, so that a login that was saved meanwhile is not deleted */
    @DELETE
    @Path("/{id}")
    @Consumes(MediaType.WILDCARD)
    public List<RegistryView> delete(@PathParam("id") UUID id, @QueryParam("revision") Long revision) {
        List<Shown> left = refusing(() -> registries.delete(id, required(revision)));
        LOG.infof("Deleted image registry %s and its login", id);
        return views(left);
    }

    /** Tries the values of the form. It changes nothing that is saved. */
    @POST
    @Path("/test")
    public TestResult test(RegistryInput in) {
        RegistryLogin login = refusing(() -> registries.loginForTest(in == null ? null : in.id(), typed(in)));
        String cause = testCall.run(login).map(fault -> fault.name().toLowerCase(Locale.ROOT)).orElse(null);
        LOG.infof("The image registry test ended: %s", Optional.ofNullable(cause).orElse("ok"));
        return new TestResult(cause == null, cause == null ? null : cause + " for " + login.secret());
    }

    private static Edit edit(UUID id, RegistryInput in) {
        long seenRevision = required(in == null ? null : in.revision());
        return new Edit(id, seenRevision, typed(in));
    }

    private static long required(Long revision) {
        if (revision == null) {
            return 0;
        }
        return revision;
    }

    private static TypedRegistry typed(RegistryInput in) {
        if (in == null) {
            throw new RegistryRefused(RegistryRefused.ADDRESS_INVALID);
        }
        return TypedRegistry.of(in.address(), in.path(), in.username(), in.secret());
    }

    private String actor() {
        String subject = OidcSubjects.of(identity);
        if (subject.isBlank()) {
            throw new ForbiddenException("A verified operator identity is required");
        }
        return subject;
    }

    private static List<RegistryView> views(List<Shown> shown) {
        return shown.stream().map(row -> new RegistryView(row.id(), row.host(), row.pathPrefix(),
                row.username(), row.secretSet(), row.selected(), row.revision())).toList();
    }

    private static <T> T refusing(Supplier<T> work) {
        try {
            return work.get();
        } catch (RegistryRefused refused) {
            Response.Status status = switch (refused.reason()) {
                case RegistryRefused.UNKNOWN -> Response.Status.NOT_FOUND;
                case RegistryRefused.CHANGED, RegistryRefused.EXISTS -> Response.Status.CONFLICT;
                default -> Response.Status.BAD_REQUEST;
            };
            throw new WebApplicationException(Response.status(status).type(MediaType.APPLICATION_JSON)
                    .entity(Map.of("reason", refused.reason())).build());
        }
    }
}
