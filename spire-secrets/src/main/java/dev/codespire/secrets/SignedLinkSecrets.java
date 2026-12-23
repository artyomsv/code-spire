package dev.codespire.secrets;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * What must not be in a log of a signed link to an object store: the link, its query, and the values in it that sign it or
 * name the key. An exception of a client can quote the link whole or in parts.
 */
public final class SignedLinkSecrets {

    private static final Set<String> SIGNING = Set.of("x-amz-signature", "x-amz-credential", "x-amz-security-token");

    private SignedLinkSecrets() {
    }

    /** For {@link SecretScrub#of(List)}. Empty when there is no link. */
    public static List<SecretScrub.Credential> of(String link) {
        List<SecretScrub.Credential> secrets = new ArrayList<>();
        if (link == null || link.isBlank()) {
            return secrets;
        }
        secrets.add(secret(link));
        int query = link.indexOf('?');
        if (query < 0) {
            return secrets;
        }
        secrets.add(secret(link.substring(query + 1)));
        for (String parameter : link.substring(query + 1).split("&")) {
            int equals = parameter.indexOf('=');
            if (equals > 0 && SIGNING.contains(parameter.substring(0, equals).toLowerCase(Locale.ROOT))) {
                addValue(secrets, parameter.substring(equals + 1));
            }
        }
        return secrets;
    }

    private static void addValue(List<SecretScrub.Credential> secrets, String value) {
        secrets.add(secret(value));
        try {
            secrets.add(secret(URLDecoder.decode(value, StandardCharsets.UTF_8)));
        } catch (IllegalArgumentException notEncoded) {
            // Its own form is enough.
        }
    }

    private static SecretScrub.Credential secret(String value) {
        return new SecretScrub.Credential(null, value);
    }
}
