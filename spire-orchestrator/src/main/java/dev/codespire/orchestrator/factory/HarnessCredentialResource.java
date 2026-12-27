package dev.codespire.orchestrator.factory;

import dev.codespire.orchestrator.attention.AttentionBroadcaster;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.jboss.logging.Logger;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The harness credential pool's operator surface (FR-F12): what every key and seat has in common, and the seat
 * sign-in. An API key is added and changed under its provider ({@link ProviderKeyResource}).
 *
 * <p>Admin only, and by ADR-022's third rule rather than its first: this is CONFIGURATION, so even
 * the listing is admin — a pool listing is an inventory of every model endpoint this deployment
 * reaches, which is the same argument that made every other registry's reads admin-only.
 *
 * <p><b>No response ever carries a key.</b> {@link HarnessCredentialPool.MemberView} has no field for
 * one, so this is a property of the type rather than of remembering to strip it — the shape the SCM
 * and LLM registries already settled on after learning that {@code hasSecret} is the most a read may
 * say.
 */
@Path("/api/harness-credentials")
@RolesAllowed("spire-admin")
@Produces(MediaType.APPLICATION_JSON)
public class HarnessCredentialResource {

    private static final Logger LOG = Logger.getLogger(HarnessCredentialResource.class);

    @Inject
    HarnessCredentialPool pool;

    @Inject
    SeatRestStore rests;

    /** A refused key is a row on the attention panel only while it is in use, so each change here can move one. */
    @Inject
    AttentionBroadcaster attention;

    @GET
    public List<HarnessCredentialPool.MemberView> list() {
        return pool.list();
    }

    /**
     * Take a member out of rotation without destroying what it paid for.
     *
     * <p>Disables rather than deletes, and the schema is what makes that the only option: a
     * {@code factory_run} row references the member and the foreign key carries no
     * {@code ON DELETE}, so a hard delete is REFUSED rather than cascaded.
     *
     * <p>This javadoc previously said the opposite — that a delete would take the attribution with
     * it — while three other places in the same change stated it correctly. The operator-facing
     * one was the wrong one.
     *
     * <p>Reversible: see {@link #enable}. Disabling the last member otherwise left an operator with
     * a pool refusing every run and an add that 409s on the label they had just disabled.
     */
    @DELETE
    @Path("/{id}")
    public Response disable(@PathParam("id") String id) {
        if (!pool.remove(uuid(id))) {
            throw new NotFoundException("no such harness credential: " + id);
        }
        attention.refresh();
        return Response.noContent().build();
    }

    /**
     * Delete a switched-off member: outright when no run used it, otherwise by erasing its secret and hiding
     * it, keeping the name a finished run shows. A member still switched on is refused (409): a build could
     * be picking it at that moment.
     */
    @POST
    @Path("/{id}/delete")
    @Consumes(MediaType.WILDCARD)
    public Response delete(@PathParam("id") String id) {
        HarnessCredentialPool.Deletion outcome = pool.delete(uuid(id));
        switch (outcome) {
            case NOT_FOUND -> throw new NotFoundException("no such harness credential: " + id);
            case STILL_ON -> throw new ClientErrorException(Response.status(Response.Status.CONFLICT)
                    .entity("harness_credential_still_on").type(MediaType.TEXT_PLAIN).build());
            case DELETED, ERASED -> LOG.warnf("harness credential %s was deleted by an operator (%s)", id, outcome);
        }
        attention.refresh();
        return Response.ok(java.util.Map.of("outcome", outcome.name())).build();
    }

    /** Return a disabled member to the pool. Disabling is not deletion, so it is not one-way. */
    @POST
    @Path("/{id}/enable")
    @Consumes(MediaType.WILDCARD)
    public Response enable(@PathParam("id") String id) {
        boolean enabled;
        try {
            enabled = pool.enable(uuid(id));
        } catch (HarnessCredentialPool.SeatTakenException taken) {
            throw new ClientErrorException(Response.status(Response.Status.CONFLICT)
                    .entity("subscription_account_taken").type(MediaType.TEXT_PLAIN).build());
        }
        if (!enabled) {
            throw new NotFoundException("no disabled harness credential with id: " + id);
        }
        attention.refresh();
        return Response.noContent().build();
    }

    /**
     * The operator says a refused key works again — a rotated secret, or restored credit.
     *
     * <p>An API key's rejection also clears when a check of it passes and when its secret is replaced
     * ({@link ProviderKeyResource}). Nothing expires one, because a key the provider refused will be
     * refused again, and a pool that retried it would spend one paid run per attempt to rediscover that.
     */
    @POST
    @Path("/{id}/clear-rejection")
    @Consumes(MediaType.WILDCARD)
    public Response clearRejection(@PathParam("id") String id) {
        if (!pool.clearRejection(uuid(id))) {
            throw new NotFoundException("no such harness credential awaiting a cleared rejection: " + id);
        }
        LOG.warnf("harness credential %s was returned to the pool by an operator", id);
        attention.refresh();
        return Response.noContent().build();
    }

    /** When a rested member comes back. */
    public record Rested(Instant restingUntil) {
    }

    /**
     * Rest a member by hand: for the default time, and never for less than it already rests. The answer says until
     * when, because the two can differ by days.
     *
     * <p>Here because <b>no harness reports a rate limit distinctly</b>, so nothing marks one
     * automatically. The run path deliberately does not infer it: {@code MODEL_UNAVAILABLE} covers a
     * provider outage as well as a rate limit and cannot tell them apart, and treating an outage as
     * exhaustion would rest every member of a small pool at once — turning a transient fault into a
     * refusal quoting a recovery time nobody can rely on.
     *
     * <p>So the mechanism exists, is tested, and is driven by an operator until a harness can say
     * "rate limited" in its own words. That is the same shape as the steer capability no shipped
     * harness declares: stated here rather than discovered later from a code path nothing reaches.
     */
    @POST
    @Path("/{id}/rest")
    @Consumes(MediaType.WILDCARD)
    public Rested rest(@PathParam("id") String id) {
        // 404 like its two siblings. It used to answer 204 whatever happened, so an operator who
        // mistyped an id -- or rested an already-refused member, whose CHECK makes the write a
        // no-op -- got a success AND a log line asserting a rest that was never written.
        return rests.restKeepingLonger(uuid(id)).map(Rested::new)
                .orElseThrow(() -> new NotFoundException("no harness credential to rest: " + id
                        + " (an already-refused member cannot rest -- clear its rejection first)"));
    }

    @Inject HarnessSignIns signIns;

    @Inject io.quarkus.security.identity.SecurityIdentity identity;

    /** What the operator types before pressing start. No secret: there is nothing for them to paste. */
    public record SignInRequest(String label, String harness) {}

    /**
     * Starts a subscription sign-in (M3.5 part F).
     *
     * <p>Answers the sign-in to watch, or the rule that stopped it. A refusal is a reason a screen maps
     * to a sentence, never a vendor message: {@code harness_unconfigured} when this deployment has no
     * image for that harness, {@code sign_in_already_running} when one is in flight, and
     * {@code harness_credential_label_taken} when the name is in use.
     */
    @POST @Path("/sign-in") @Consumes(MediaType.APPLICATION_JSON)
    public Response startSignIn(SignInRequest request) {
        if (request == null || blank(request.label()) || blank(request.harness())) {
            throw badRequest("a label and a harness are required");
        }
        String actor = dev.codespire.orchestrator.security.OidcSubjects.of(identity);
        if (actor.isBlank()) throw new jakarta.ws.rs.ForbiddenException("A verified operator identity is required");
        HarnessSignIns.Started started = signIns.start(request.label().trim(), request.harness().trim(), actor);
        if (started.refusal() != null) {
            return Response.status(Response.Status.CONFLICT)
                    .entity(java.util.Map.of("reason", started.refusal())).build();
        }
        // No log line carries the code. It is short-lived and single-use, but a log is neither.
        LOG.infof("started a %s sign-in", request.harness());
        return Response.ok(started.view()).build();
    }

    /** What the operator must do now, polled by the screen while they walk to their phone. */
    @GET @Path("/sign-in/{id}")
    public HarnessSignIns.View signIn(@PathParam("id") String id) {
        return signIns.get(uuid(id)).orElseThrow(() -> new NotFoundException("no sign-in: " + id));
    }

    /** The one in flight for a harness, so a reopened screen finds it again rather than starting a second. */
    @GET @Path("/sign-in")
    public Response signInProgress(@jakarta.ws.rs.QueryParam("harness") String harness) {
        if (blank(harness)) throw badRequest("a harness is required");
        return signIns.inProgress(harness.trim())
                .map(view -> Response.ok(view).build())
                .orElseGet(() -> Response.noContent().build());
    }

    /** The operator gave up. Stops the unit rather than leaving it waiting out its ceiling. */
    @DELETE @Path("/sign-in/{id}")
    public Response cancelSignIn(@PathParam("id") String id) {
        if (!signIns.cancel(uuid(id), "the operator cancelled it")) {
            throw new NotFoundException("no sign-in in progress: " + id);
        }
        return Response.noContent().build();
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static UUID uuid(String id) {
        try {
            return UUID.fromString(id);
        } catch (IllegalArgumentException e) {
            throw badRequest("not a credential id: " + id);
        }
    }

    private static ClientErrorException badRequest(String message) {
        return new ClientErrorException(
                Response.status(Response.Status.BAD_REQUEST).entity(message).build());
    }

}
