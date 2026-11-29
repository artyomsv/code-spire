package dev.codespire.runtime.k8s;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.runtime.RegistryCredential;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The bearer-token exchange a registry asks for on a 401: the request to its token realm, and the token in the reply.
 *
 * <p>The credential goes to the realm only, only when it is for this image's registry, and only over HTTPS or to a
 * loopback host. A reply is a credential, so no failure quotes it.
 */
final class RegistryToken {

    private static final Pattern CHALLENGE_PARAM = Pattern.compile("(\\w+)=\"([^\"]*)\"");

    private static final String BEARER = "Bearer";

    private static final ObjectMapper JSON = new ObjectMapper();

    private RegistryToken() {
    }

    /** The token request a {@code WWW-Authenticate} challenge asks for, carrying the credential when it may. */
    static HttpRequest.Builder request(String challenge, ImageReference image, RegistryCredential credentialOrNull) {
        Map<String, String> params = challengeParams(challenge);
        String realm = params.get("realm");
        if (!challenge.regionMatches(true, 0, BEARER, 0, BEARER.length()) || realm == null) {
            throw new IllegalStateException("The registry for " + image.repositoryAsWritten()
                    + " asks for an authentication this reader does not speak");
        }
        URI tokenUri = tokenUri(realm, params, image);
        HttpRequest.Builder request = HttpRequest.newBuilder(tokenUri).GET().header("Accept", "application/json");
        if (isFor(credentialOrNull, image)) {
            if (!ImageReference.mayCarryCredential(tokenUri)) {
                throw new IllegalStateException("The token realm of " + image.repositoryAsWritten()
                        + " is not HTTPS: the registry credential was not sent");
            }
            request.header("Authorization", basic(credentialOrNull));
        }
        return request;
    }

    /** The token of a realm's reply; a status other than 200, no JSON or no token fails naming the image only. */
    static String read(HttpResponse<byte[]> response, ImageReference image) throws IOException {
        if (response.statusCode() != 200) {
            throw new IllegalStateException("The token service for " + image.repositoryAsWritten()
                    + " answered " + response.statusCode());
        }
        JsonNode reply;
        try {
            reply = JSON.readTree(response.body());
        } catch (IOException e) {
            // The parser's message can quote the reply, and a token reply is a credential.
            throw new IOException("The token service for " + image.repositoryAsWritten() + " answered no JSON");
        }
        String token = reply.path("token").asText(reply.path("access_token").asText(""));
        if (token.isEmpty()) {
            throw new IllegalStateException("The token service for " + image.repositoryAsWritten() + " gave no token");
        }
        return token;
    }

    private static Map<String, String> challengeParams(String challenge) {
        Map<String, String> params = new LinkedHashMap<>();
        Matcher m = CHALLENGE_PARAM.matcher(challenge);
        while (m.find()) {
            params.put(m.group(1).toLowerCase(Locale.ROOT), m.group(2));
        }
        return params;
    }

    private static URI tokenUri(String realm, Map<String, String> params, ImageReference image) {
        StringBuilder url = new StringBuilder(realm).append(realm.contains("?") ? '&' : '?');
        if (params.containsKey("service")) {
            url.append("service=").append(URLEncoder.encode(params.get("service"), StandardCharsets.UTF_8)).append('&');
        }
        String scope = params.getOrDefault("scope", "repository:" + image.repository() + ":pull");
        url.append("scope=").append(URLEncoder.encode(scope, StandardCharsets.UTF_8));
        return URI.create(url.toString());
    }

    private static boolean isFor(RegistryCredential credential, ImageReference image) {
        return credential != null && credential.registry() != null
                && ImageReference.parse(credential.registry() + "/x:v").registryHost()
                        .equalsIgnoreCase(image.registryHost());
    }

    private static String basic(RegistryCredential credential) {
        String pair = credential.username() + ":" + credential.secret();
        return "Basic " + Base64.getEncoder().encodeToString(pair.getBytes(StandardCharsets.UTF_8));
    }
}
