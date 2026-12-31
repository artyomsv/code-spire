package dev.codespire.imagestore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What proves to one registry who is asking for one repository. The registry says in its refusal where a token is given
 * (its realm), and the login goes there. A registry without tokens asks for the login itself.
 *
 * <p>So the login goes to the registry it belongs to and to the realm which that registry names, and nowhere else. A
 * realm that points on to another place is refused.
 */
final class BearerTokens {

    private static final Pattern PARAMETER = Pattern.compile("(\\w+)=\"([^\"]*)\"");

    /** What a header can carry. */
    private static final Pattern TOKEN = Pattern.compile("[\\x21-\\x7e]+");

    private static final int LONGEST_ANSWER = 64 * 1024;

    private static final ObjectMapper JSON = new ObjectMapper();

    private final RegistryClient client;

    private final String scope;

    private final RegistryLogin loginOrNull;

    private volatile String authorization;

    BearerTokens(RegistryClient client, String scope, RegistryLogin loginOrNull) {
        this.client = client;
        this.scope = scope;
        this.loginOrNull = loginOrNull;
    }

    /** The header for the registry, or null before it asked for one. */
    String authorization() {
        return authorization;
    }

    /** Answers a refusal of the registry. Without a login the token is that of a stranger. */
    void renew(List<String> challenges) {
        // Before the first token the registry can say it too, and then it only asks for one.
        if (authorization != null && isTooLittle(challenges)) {
            throw refused(challenges);
        }
        for (String challenge : challenges) {
            if (isScheme(challenge, "Bearer")) {
                authorization = "Bearer " + token(parameters(challenge));
                return;
            }
        }
        if (loginOrNull == null || challenges.stream().noneMatch(challenge -> isScheme(challenge, "Basic"))) {
            throw refused();
        }
        authorization = basic();
    }

    /** What it means that the registry refuses what it just asked for. */
    ImageStoreException refused(List<String> challenges) {
        return loginOrNull != null && isTooLittle(challenges)
                ? new ImageStoreException(ImageStoreFault.REFUSED_WRITE) : refused();
    }

    /** Nobody gave a login for a published part, so none was refused: the part is not there for a stranger. */
    private ImageStoreException refused() {
        return new ImageStoreException(
                loginOrNull == null ? ImageStoreFault.BLOCK_MISSING : ImageStoreFault.REFUSED_LOGIN);
    }

    /** The registry knows who is asking, and that one may not do this. */
    private static boolean isTooLittle(List<String> challenges) {
        return challenges.stream().anyMatch(challenge -> isScheme(challenge, "Bearer")
                && "insufficient_scope".equals(parameters(challenge).get("error")));
    }

    private String token(Map<String, String> question) {
        Call call = new Call("GET", realm(question), "application/json", null, client.limits().document());
        return client.send(call, loginOrNull == null ? null : basic(), response -> {
            int status = response.getCode();
            if (Answers.isTrouble(status)) {
                throw new ImageStoreException(ImageStoreFault.UNREACHABLE);
            }
            if (status != 200) {
                throw refused();
            }
            return read(Answers.body(response, LONGEST_ANSWER));
        });
    }

    private URI realm(Map<String, String> question) {
        String realm = question.getOrDefault("realm", "");
        StringBuilder address = new StringBuilder(realm).append(realm.contains("?") ? '&' : '?');
        if (question.containsKey("service")) {
            address.append("service=").append(encoded(question.get("service"))).append('&');
        }
        address.append("scope=").append(encoded(scope));
        try {
            return URI.create(address.toString());
        } catch (IllegalArgumentException e) {
            throw refused();
        }
    }

    private String read(byte[] answer) {
        String token;
        try {
            JsonNode document = JSON.readTree(answer);
            token = document.path("token").asText(document.path("access_token").asText(""));
        } catch (IOException e) {
            // The parser's words can quote the answer, and the answer is a credential.
            throw refused();
        }
        if (!TOKEN.matcher(token).matches()) {
            throw refused();
        }
        return token;
    }

    private String basic() {
        String pair = loginOrNull.username() + ":" + loginOrNull.secret();
        return "Basic " + Base64.getEncoder().encodeToString(pair.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean isScheme(String challenge, String scheme) {
        return challenge.regionMatches(true, 0, scheme, 0, scheme.length());
    }

    /** The first value of a name counts: a second scheme in the same header has a realm of its own. */
    private static Map<String, String> parameters(String challenge) {
        Map<String, String> parameters = new HashMap<>();
        Matcher found = PARAMETER.matcher(challenge);
        while (found.find()) {
            parameters.putIfAbsent(found.group(1).toLowerCase(Locale.ROOT), found.group(2));
        }
        return parameters;
    }

    private static String encoded(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
