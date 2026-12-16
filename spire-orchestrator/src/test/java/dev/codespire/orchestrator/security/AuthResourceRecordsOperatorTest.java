package dev.codespire.orchestrator.security;

import dev.codespire.orchestrator.operator.OperatorDirectory;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.security.runtime.QuarkusSecurityIdentity;
import org.eclipse.microprofile.jwt.Claims;
import org.eclipse.microprofile.jwt.JsonWebToken;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code /api/me} records the signed-in operator, and never their email address.
 *
 * <p>Found on the first production install: nothing called {@link OperatorDirectory#seen}, so
 * Settings → Operators said "Nobody has signed in yet" to an operator who had. A plain unit test
 * because the JWT branch never runs under {@code @TestSecurity} (see {@link OidcSubjectsTest}), and
 * the email case lives only there: on that realm {@code preferred_username} is the email address.
 */
class AuthResourceRecordsOperatorTest {

    private static final String SUBJECT = "TEST-SUBJECT-0001";

    private static final String VERSION = "0.0.0-TEST";

    @Test
    void aViewerReadsTheConfiguredVersion() {
        assertEquals(VERSION, versionWithAuthentication(withRole(OperatorRoles.VIEWER)));
    }

    @Test
    void anAdminAloneReadsTheConfiguredVersion() {
        assertEquals(VERSION, versionWithAuthentication(withRole(OperatorRoles.ADMIN)));
    }

    @Test
    void aTokenWithOnlyAnotherRoleReadsNoVersion() {
        assertEquals("", versionWithAuthentication(withRole("TEST-other-app-role")));
    }

    @Test
    void anAnonymousCallerReadsNoVersionWhileAuthenticationIsOn() {
        assertEquals("", versionWithAuthentication(anonymous()));
    }

    /** The %dev profile runs with authentication off, and there the rail must still name the build. */
    @Test
    void anAnonymousCallerReadsTheVersionWhileAuthenticationIsOff() {
        AuthResource resource = withVersion(resource(new RecordingDirectory(), anonymous()));
        resource.authEnabled = false;
        assertEquals(VERSION, resource.me().version());
    }

    private static String versionWithAuthentication(SecurityIdentity identity) {
        return withVersion(resource(new RecordingDirectory(), identity)).me().version();
    }

    private static AuthResource withVersion(AuthResource resource) {
        resource.version = VERSION;
        return resource;
    }

    private static SecurityIdentity anonymous() {
        return QuarkusSecurityIdentity.builder().setAnonymous(true).build();
    }

    private static SecurityIdentity withRole(String role) {
        return QuarkusSecurityIdentity.builder()
                .setPrincipal(jwt(Map.of(Claims.sub.name(), SUBJECT), "TEST-version-reader"))
                .addRole(role)
                .build();
    }

    @Test
    void recordsTheNameAndAnEmptyUsernameWhenTheLoginIsAnEmail() {
        RecordingDirectory directory = new RecordingDirectory();

        resource(directory, identityOf(jwt(Map.of(
                Claims.sub.name(), SUBJECT,
                "preferred_username", "test-operator@example.invalid",
                "name", "TEST Operator"), "test-operator@example.invalid"))).me();

        assertEquals(List.of(List.of(SUBJECT, "", "TEST Operator")), directory.seen);
    }

    @Test
    void recordsAPlainLoginAsTheUsername() {
        RecordingDirectory directory = new RecordingDirectory();

        resource(directory, identityOf(jwt(Map.of(
                Claims.sub.name(), SUBJECT,
                "preferred_username", "test-operator",
                "name", "TEST Operator"), "test-operator"))).me();

        assertEquals(List.of(List.of(SUBJECT, "test-operator", "TEST Operator")), directory.seen);
    }

    /** No {@code name} claim and an email login: nothing is left to show but the subject. */
    @Test
    void neverFallsBackToAnEmailForTheDisplayName() {
        RecordingDirectory directory = new RecordingDirectory();

        resource(directory, identityOf(jwt(Map.of(
                Claims.sub.name(), SUBJECT,
                "preferred_username", "test-operator@example.invalid"), "test-operator@example.invalid"))).me();

        assertEquals(List.of(List.of(SUBJECT, "", "")), directory.seen);
    }

    /** No JWT and a principal named by email: the subject itself would be the email, so nothing is written. */
    @Test
    void recordsNothingWhenTheSubjectIsAnEmail() {
        RecordingDirectory directory = new RecordingDirectory();

        resource(directory, QuarkusSecurityIdentity.builder()
                .setPrincipal(new io.quarkus.security.runtime.QuarkusPrincipal("test-operator@example.invalid"))
                .build()).me();

        assertTrue(directory.seen.isEmpty());
    }

    @Test
    void recordsNothingForAnAnonymousCaller() {
        RecordingDirectory directory = new RecordingDirectory();

        resource(directory, QuarkusSecurityIdentity.builder().setAnonymous(true).build()).me();

        assertTrue(directory.seen.isEmpty());
    }

    /** {@code seen} never throws by design, and the session probe must answer even if it did. */
    @Test
    void stillAnswersWhenRecordingFails() {
        OperatorDirectory failing = new OperatorDirectory() {
            @Override
            public void seen(String subject, String username, String displayName) {
                throw new IllegalStateException("TEST failure");
            }

            @Override
            public String changelogSeen(String subject) {
                throw new IllegalStateException("TEST failure");
            }
        };

        AuthResource.Me me = resource(failing, identityOf(jwt(Map.of(Claims.sub.name(), SUBJECT), "test-operator"))).me();

        assertEquals(SUBJECT, me.subject());
    }

    /** An operator whose marker cannot be read gets null, never the empty marker the dashboard overwrites. */
    @Test
    void anUnreadableChangelogMarkerIsNull() {
        OperatorDirectory failing = new RecordingDirectory() {
            @Override
            public String changelogSeen(String subject) {
                throw new IllegalStateException("TEST failure");
            }
        };
        SecurityIdentity viewer = QuarkusSecurityIdentity.builder()
                .setPrincipal(jwt(Map.of(Claims.sub.name(), SUBJECT), "test-operator"))
                .addRole("spire-viewer")
                .build();

        assertNull(resource(failing, viewer).me().changelogSeenVersion());
    }

    /** The live socket's close handler asks {@code /api/me} before every reconnect; the same sighting is written once. */
    @Test
    void anIdenticalProbeWithinTheWindowWritesNothing() {
        RecordingDirectory directory = new RecordingDirectory();
        RecentOperatorSightings sightings = new RecentOperatorSightings();
        Instant[] now = {Instant.parse("1970-01-01T00:00:00Z")};
        sightings.clock = () -> now[0];
        SecurityIdentity identity = identityOf(jwt(Map.of(Claims.sub.name(), SUBJECT, "name", "TEST Operator"), "test-operator"));

        resource(directory, identity, sightings).me();
        now[0] = now[0].plusSeconds(59);
        resource(directory, identity, sightings).me();
        assertEquals(1, directory.seen.size());

        now[0] = now[0].plusSeconds(2);
        resource(directory, identity, sightings).me();
        assertEquals(2, directory.seen.size(), "past the window the sighting is written again");
    }

    @Test
    void aChangedDisplayNameIsWrittenAtOnce() {
        RecordingDirectory directory = new RecordingDirectory();
        RecentOperatorSightings sightings = new RecentOperatorSightings();
        sightings.clock = () -> Instant.parse("1970-01-01T00:00:00Z");

        resource(directory, identityOf(jwt(Map.of(Claims.sub.name(), SUBJECT, "name", "TEST Operator"), "test-operator")),
                sightings).me();
        resource(directory, identityOf(jwt(Map.of(Claims.sub.name(), SUBJECT, "name", "TEST Operator Renamed"), "test-operator")),
                sightings).me();

        assertEquals(List.of(
                List.of(SUBJECT, "test-operator", "TEST Operator"),
                List.of(SUBJECT, "test-operator", "TEST Operator Renamed")), directory.seen);
    }

    private static AuthResource resource(OperatorDirectory directory, SecurityIdentity identity) {
        return resource(directory, identity, new RecentOperatorSightings());
    }

    private static AuthResource resource(OperatorDirectory directory, SecurityIdentity identity,
                                         RecentOperatorSightings sightings) {
        AuthResource resource = new AuthResource();
        resource.directory = directory;
        resource.sightings = sightings;
        resource.identity = identity;
        resource.authEnabled = true;
        return resource;
    }

    private static SecurityIdentity identityOf(JsonWebToken jwt) {
        return QuarkusSecurityIdentity.builder().setPrincipal(jwt).build();
    }

    /** Overrides the two methods {@code me} reaches, so no database is opened (CLAUDE.md, saga fakes). */
    private static class RecordingDirectory extends OperatorDirectory {
        final List<List<String>> seen = new ArrayList<>();

        @Override
        public String changelogSeen(String subject) {
            return "";
        }

        @Override
        public void seen(String subject, String username, String displayName) {
            seen.add(List.of(subject, username, displayName));
        }
    }

    private static JsonWebToken jwt(Map<String, String> claims, String principalName) {
        return new JsonWebToken() {
            @Override
            public String getName() {
                return principalName;
            }

            @Override
            public Set<String> getClaimNames() {
                return claims.keySet();
            }

            @Override
            @SuppressWarnings("unchecked")
            public <T> T getClaim(String claimName) {
                return (T) claims.get(claimName);
            }
        };
    }
}
