package dev.codespire.secrets;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SignedLinkSecretsTest {

    private static final String LINK = "https://store.invalid/TEST-bucket/TEST-object?X-Amz-Algorithm=AWS4-HMAC-SHA256"
            + "&X-Amz-Credential=TEST-ACCESS-KEY%2F19700101%2Fus-east-1%2Fs3%2Faws4_request&X-Amz-Expires=1800"
            + "&X-Amz-Signature=TEST0000signature";

    private final SecretScrub scrub = SecretScrub.of(SignedLinkSecrets.of(LINK));

    @Test
    void theWholeLinkIsRemoved() {
        assertEquals("no route to " + SecretScrub.REDACTED, scrub.clean("no route to " + LINK));
    }

    @Test
    void aPartOfTheLinkIsRemoved() {
        String query = LINK.substring(LINK.indexOf('?') + 1);

        assertFalse(scrub.clean("GET /TEST-object?" + query).contains("X-Amz-Signature"));
        assertFalse(scrub.clean("signature TEST0000signature does not match").contains("TEST0000signature"));
        assertFalse(scrub.clean("key TEST-ACCESS-KEY/19700101/us-east-1/s3/aws4_request").contains("TEST-ACCESS-KEY"));
    }

    @Test
    void noLinkHidesNothing() {
        assertTrue(SignedLinkSecrets.of(null).isEmpty());
        assertTrue(SignedLinkSecrets.of(" ").isEmpty());
    }
}
