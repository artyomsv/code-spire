package dev.codespire.orchestrator.security;

import dev.codespire.orchestrator.operator.OperatorDirectory;
import dev.codespire.orchestrator.operator.ReleaseVersion;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.resteasy.reactive.Cache;

import java.net.URI;
import java.util.List;
import java.util.Set;

/**
 * What the dashboard needs to know about its own session (D10 slice 4).
 *
 * <p>The interface cannot render correctly without this. It has to distinguish three states that
 * otherwise look identical from the browser: authentication is switched off entirely (dev — show no
 * login at all), it is on and nobody is signed in (show a login), and it is on and someone is
 * (show the dashboard, with admin actions hidden from a viewer).
 */
@Path("/api")
@Produces(MediaType.APPLICATION_JSON)
public class AuthResource {

    private static final org.jboss.logging.Logger LOG = org.jboss.logging.Logger.getLogger(AuthResource.class);

    @Inject
    SecurityIdentity identity;

    @Inject
    OperatorDirectory directory;

    @Inject
    RecentOperatorSightings sightings;

    @ConfigProperty(name = "spire.security.auth-enabled", defaultValue = "true")
    boolean authEnabled;

    /** The Quarkus application version, which defaults to the Gradle project version supplied at build time. */
    @ConfigProperty(name = "quarkus.application.version", defaultValue = "")
    String version;

    /**
     * @param authEnabled whether this deployment authenticates at all
     * @param authenticated whether THIS caller is signed in
     * @param user the signed-in operator, or empty
     * @param roles the operator's spire roles, or empty
     * @param subject the caller's own OIDC subject, or empty
     * @param version the deployed version, shown in the rail; with authentication on, empty unless
     *     the caller holds an operator role, so an outsider (or a token with only other realm roles)
     *     cannot learn which release to probe
     * @param changelogSeenVersion the newest release this operator has seen in the changelog, empty when
     *     none is recorded, or null when it could not be read (the dashboard then shows and writes nothing);
     *     the dashboard's "What's new" dialog compares it with its bundled releases
     */
    public record Me(boolean authEnabled, boolean authenticated, String user, List<String> roles,
                     String subject, String version, String changelogSeenVersion) {
    }

    /** The body of {@code PUT /api/me/changelog-seen}. */
    public record ChangelogSeen(String version) {
    }

    /**
     * Deliberately public — the one exception to this service's deny-by-default policy.
     *
     * <p>A browser must be able to ask whether it needs to log in <em>before</em> it has logged in;
     * gating this behind authentication would make the answer unobtainable exactly when it is needed.
     * It is safe to expose because, with authentication on, it describes the caller, not the system: an
     * anonymous caller learns only that authentication is switched on, which the login redirect would
     * tell them anyway. The version goes only to an operator then. With authentication off (dev and test
     * only, {@link OperatorAuthorization}) everyone reads the dashboard, and the version with it.
     *
     * <p>{@code no-store}: the answer differs by caller, so no shared cache may keep one operator's
     * answer, version included, and serve it to another.
     */
    @GET
    @Path("/me")
    @Cache(noStore = true)
    public Me me() {
        boolean signedIn = !identity.isAnonymous();
        if (signedIn) {
            recordSignedIn();
        }
        return new Me(
                authEnabled,
                signedIn,
                signedIn ? identity.getPrincipal().getName() : "",
                signedIn ? spireRoles(identity.getRoles()) : List.of(),
                signedIn ? OidcSubjects.of(identity) : "",
                isOperator() ? version : "",
                signedIn && isOperator() ? seenChangelogVersion() : "");
    }

    /**
     * Records the newest release the caller has seen in the dashboard's changelog: the "What's new"
     * dialog closed, or the changelog page opened. A display marker that grants nothing; a version
     * lower than the stored one is ignored. 400 for anything that is not {@code X.Y.Z}.
     */
    @PUT
    @Path("/me/changelog-seen")
    @Consumes(MediaType.APPLICATION_JSON)
    @RolesAllowed({OperatorRoles.VIEWER, OperatorRoles.ADMIN})
    public Response changelogSeen(ChangelogSeen body) {
        ReleaseVersion seen = ReleaseVersion.parse(body == null ? null : body.version()).orElse(null);
        if (seen == null) {
            return Response.status(Response.Status.BAD_REQUEST).build();
        }
        if (!identity.isAnonymous()) {
            directory.markChangelogSeen(OidcSubjects.of(identity), seen);
        }
        return Response.noContent().build();
    }

    /** The caller's marker; null when it cannot be read, which the dashboard answers with nothing. */
    private String seenChangelogVersion() {
        try {
            return directory.changelogSeen(OidcSubjects.of(identity));
        } catch (RuntimeException e) {
            LOG.warn("could not read the operator's last seen changelog version", e);
            return null;
        }
    }

    /**
     * Records the caller in the operator directory, so a screen can show their name.
     *
     * <p>On the session probe because every dashboard load asks it, which is exactly "who has been
     * here". The live socket's close handler ({@code useLiveSocket}) asks it too, before every
     * reconnect, so {@link RecentOperatorSightings} skips an identical sighting within 60 s: a
     * flapping socket must not become a write stream, while a changed name is written at once. Names
     * go through {@link OperatorNames}, which drops every email address: on a realm whose login is
     * the email, the username is stored empty and the {@code name} claim is shown. A subject that is
     * itself an email (no JWT, a principal named by email) is not recorded at all.
     *
     * <p>{@link OperatorDirectory#seen} never throws by design; the catch keeps that promise here too,
     * because a dashboard that cannot load its session over a display table is the worse outcome.
     */
    private void recordSignedIn() {
        String subject = OidcSubjects.of(identity);
        if (OperatorNames.withoutEmail(subject).isEmpty()) {
            return;
        }
        String username = OperatorNames.username(identity);
        String displayName = OperatorNames.displayName(identity);
        if (!sightings.isNew(subject, username, displayName)) {
            return;
        }
        try {
            directory.seen(subject, username, displayName);
            sightings.remember(subject, username, displayName);
        } catch (RuntimeException e) {
            LOG.warn("could not record the signed-in operator", e);
        }
    }

    /**
     * The dashboard's read boundary. With authentication on, a viewer or an admin, not merely a valid
     * token; an anonymous identity holds no role, so the role test alone refuses it. With it off (dev and test only, {@link OperatorAuthorization}), everyone reads the
     * dashboard, so everyone reads the version too.
     */
    private boolean isOperator() {
        if (!authEnabled) {
            return true;
        }
        return identity.hasRole(OperatorRoles.VIEWER) || identity.hasRole(OperatorRoles.ADMIN);
    }

    /** Only this application's own roles; an operator's other realm roles are not our business. */
    private static List<String> spireRoles(Set<String> roles) {
        return roles.stream().filter(r -> r.startsWith("spire-")).sorted().toList();
    }

    /**
     * The dashboard's login entry point.
     *
     * <p>A single-page app cannot start an authorization-code flow from {@code fetch} — the redirect
     * is cross-origin and the browser reports it as an opaque failure. So the interface navigates the
     * whole window here instead. This path is protected, so an anonymous request is redirected to the
     * identity provider; once the flow completes the framework restores this path, and the operator
     * lands back on the dashboard rather than on a JSON document.
     */
    /**
     * Where a chained sign-in goes next. A session is per prefix (ADR-022), so a cold sign-in has to
     * establish three of them — and each one needs a real navigation, because a cookie cannot be minted
     * by {@code fetch}. Returning the operator to {@code /} after each meant the dashboard booted,
     * fetched, discovered the next missing session and navigated again: three renders thrown away, seen
     * as the app blanking and restarting.
     *
     * <p>Handing off to the next prefix instead keeps it a single redirect sequence. The browser follows
     * redirects without rendering the documents in between, so the dashboard is painted exactly once.
     *
     * <p>Only when asked, via {@code chain=1}. Without the parameter this endpoint still answers
     * {@code /} exactly as before, which is what keeps the session probes honest: they read this path to
     * ask "does my prefix have a session", and an answer that depended on a LATER prefix would make a
     * healthy service look unauthenticated. It is also why no client-supplied URL is ever redirected to
     * — the hop is this constant, so the parameter cannot become an open redirect.
     */
    private static final String CHAINED_NEXT = "/gw/auth/login?chain=1";

    @GET
    @Path("/auth/login")
    @RolesAllowed({OperatorRoles.VIEWER, OperatorRoles.ADMIN})
    public Response login(@QueryParam("chain") String chain) {
        return Response.seeOther(URI.create("1".equals(chain) ? CHAINED_NEXT : "/")).build();
    }

    /**
     * A code-flow callback the framework did not claim — send the operator to the dashboard.
     *
     * <p>The redirect path is normally intercepted by the OIDC mechanism before routing ever sees it,
     * but only while there is a state cookie to match the callback's {@code state} against. That cookie
     * lives five minutes by default, so a login page left open past it — or submitted twice — produces
     * a callback the mechanism declines, which then falls through to ordinary routing and finds no
     * resource here. The result was a **404 immediately after entering valid credentials**, which reads
     * as the sign-in being broken.
     *
     * <p>Nothing is authenticated by this method: reaching it at all means the request already
     * satisfied the policy on this prefix, so the session exists and the sensible answer is the page
     * the operator was trying to get to. A genuine callback still never arrives here.
     *
     * <p>In dev the fall-through was worse than a bare 404: Quarkus answers an unmatched path with its
     * development "resources overview" page, which lists every endpoint in the service. It is
     * dev-mode-only ({@code io.quarkus.vertx.http.runtime.devmode}) and was never publicly reachable —
     * the policy answers an anonymous request with a redirect — but it did disclose the API surface to
     * any signed-in operator, including a viewer.
     */
    @GET
    @Path("/auth/callback")
    @RolesAllowed({OperatorRoles.VIEWER, OperatorRoles.ADMIN})
    public Response staleCallback() {
        return Response.seeOther(URI.create("/")).build();
    }
}
