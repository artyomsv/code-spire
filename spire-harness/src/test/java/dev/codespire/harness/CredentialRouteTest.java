package dev.codespire.harness;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** A route names the model calls whose 401 is a refused credential, and the model proxy can log them by name. */
class CredentialRouteTest {

    private static final String ORIGIN = "https://TEST-vendor.example.test";

    @Test
    void aModelCallPathMustBeOneOfTheExactPaths() {
        // A prefix route is logged as the prefix and *, so a model call under a prefix only could never be counted.
        assertThrows(IllegalArgumentException.class, () -> new CredentialRoute(ORIGIN,
                CredentialRoute.Injection.BEARER, Set.of("/TEST/model"), List.of("/TEST/prefix/"),
                Set.of("/TEST/prefix/model")));
    }

    @Test
    void aRouteWithNoModelCallPathIsRefused() {
        // A refused credential could never be seen, so its pool member would never be marked.
        assertThrows(IllegalArgumentException.class, () -> new CredentialRoute(ORIGIN,
                CredentialRoute.Injection.BEARER, Set.of("/TEST/model"), List.of(), Set.of()));
    }

    @Test
    void aModelCallAmongTheExactPathsIsKept() {
        CredentialRoute route = new CredentialRoute(ORIGIN, CredentialRoute.Injection.X_API_KEY,
                Set.of("/TEST/model", "/TEST/models"), List.of(), Set.of("/TEST/model"));

        assertEquals(Set.of("/TEST/model"), route.modelCallPaths());
    }
}
