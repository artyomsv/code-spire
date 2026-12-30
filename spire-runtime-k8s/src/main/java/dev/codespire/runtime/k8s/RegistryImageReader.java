package dev.codespire.runtime.k8s;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.runtime.ImageDescription;
import dev.codespire.runtime.ImageReadFailure;
import dev.codespire.runtime.ImageReadFailure.Category;
import dev.codespire.runtime.RegistryCredential;
import java.io.IOException;
import java.net.http.HttpClient;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Reads an image's labels and its pin from the registry's HTTP API, with no daemon and no pod.
 *
 * <p>One resolution gives both: the pin is the {@code Docker-Content-Digest} of the first manifest answer for the
 * tag (the index digest for a multi-platform image, which is what a pull by digest resolves), and the labels are
 * those of the linux/amd64 config behind that same answer. A tag that moves between two reads cannot make them
 * describe different images. Every body is hashed and must match the digest it was asked for or announced with,
 * so a hop that alters a document cannot change the labels read for a pin.
 *
 * <p>The credential is sent to the token realm only, never to the registry, and only when it is for this
 * image's registry ({@link RegistryToken}). Failures carry only a category and any HTTP status.
 */
public final class RegistryImageReader {

    /** One deadline covers every request, redirect, body and retry wait in a describe. */
    static final Duration DESCRIBE_DEADLINE = Duration.ofSeconds(90);

    private static final String ACCEPT_MANIFESTS = "application/vnd.oci.image.index.v1+json, "
            + "application/vnd.docker.distribution.manifest.list.v2+json, "
            + "application/vnd.oci.image.manifest.v1+json, "
            + "application/vnd.docker.distribution.manifest.v2+json";

    private static final String ACCEPT_CONFIG = "application/json";

    private static final String MANIFESTS = "manifests/";

    private static final String BLOBS = "blobs/";

    private static final String SHA256 = "sha256:";

    private static final ObjectMapper JSON = new ObjectMapper();

    private final RegistrySession.Target target;

    public RegistryImageReader(HttpClient http, RegistryCredential credentialOrNull) {
        this(http, credentialOrNull, DESCRIBE_DEADLINE);
    }

    RegistryImageReader(HttpClient http, RegistryCredential credentialOrNull, Duration deadline) {
        this(new RegistrySession.Target(Objects.requireNonNull(http, "http")::sendAsync, credentialOrNull,
                Objects.requireNonNull(deadline, "deadline"), RegistryExchange.Time.SYSTEM));
    }

    RegistryImageReader(RegistrySession.Target target) {
        this.target = target;
    }

    public ImageDescription describe(String image) {
        ImageReference reference = ImageReference.parse(image);
        RegistrySession session = new RegistrySession(target, reference);
        try {
            RegistrySession.Reply first = session.get(MANIFESTS + reference.reference(), ACCEPT_MANIFESTS,
                    RegistrySession.Document.REQUESTED_MANIFEST);
            String digest = firstDigest(first, reference);
            String pinned = reference.digestPinned() ? image : reference.repositoryAsWritten() + "@" + digest;
            JsonNode manifest = platformManifest(session, parse(first));
            String configDigest = manifest.path("config").path("digest").asText("");
            if (configDigest.isEmpty()) {
                throw new ImageReadFailure(Category.INVALID_DATA, 200);
            }
            JsonNode config = parse(fetchByDigest(session, BLOBS + configDigest));
            return new ImageDescription(pinned, labelsOf(config.path("config").path("Labels")));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ImageReadFailure(Category.INTERRUPTED, null);
        }
    }

    /**
     * The digest of the first answer is the sha256 of its body; a digest the registry announced, or the one the
     * reference asked for, must be that same value.
     */
    private static String firstDigest(RegistrySession.Reply first, ImageReference reference) {
        String actual = sha256(first.body());
        if (first.digestHeader() != null && !first.digestHeader().equals(actual)) {
            throw new ImageReadFailure(Category.DIGEST, 200);
        }
        if (reference.digestPinned() && !reference.reference().equals(actual)) {
            throw new ImageReadFailure(Category.DIGEST, 200);
        }
        return actual;
    }

    /** An index leads to its linux/amd64 manifest, fetched by digest; a single manifest is its own. */
    private static JsonNode platformManifest(RegistrySession session, JsonNode top)
            throws InterruptedException {
        if (!top.has("manifests")) {
            return top;
        }
        return parse(fetchByDigest(session, MANIFESTS + platformManifestDigest(top)));
    }

    /** Fetches {@code manifests/<digest>} or {@code blobs/<digest>} and refuses a body whose sha256 is not that digest. */
    private static RegistrySession.Reply fetchByDigest(RegistrySession session, String path)
            throws InterruptedException {
        String digest = path.substring(path.indexOf('/') + 1);
        if (!digest.matches("sha256:[0-9a-f]{64}")) {
            throw new ImageReadFailure(Category.DIGEST, 200);
        }
        String accept = path.startsWith(BLOBS) ? ACCEPT_CONFIG : ACCEPT_MANIFESTS;
        RegistrySession.Reply reply = session.get(path, accept, RegistrySession.Document.DEPENDENCY);
        if (!sha256(reply.body()).equals(digest)) {
            throw new ImageReadFailure(Category.DIGEST, 200);
        }
        return reply;
    }

    private static String platformManifestDigest(JsonNode index) {
        JsonNode first = null;
        for (JsonNode entry : index.path("manifests")) {
            if (first == null) {
                first = entry;
            }
            JsonNode platform = entry.path("platform");
            if ("linux".equals(platform.path("os").asText()) && "amd64".equals(platform.path("architecture").asText())) {
                return entry.path("digest").asText();
            }
        }
        if (first == null || first.path("digest").asText("").isEmpty()) {
            throw new ImageReadFailure(Category.INVALID_DATA, 200);
        }
        return first.path("digest").asText();
    }

    private static Map<String, String> labelsOf(JsonNode labels) {
        Map<String, String> out = new LinkedHashMap<>();
        if (labels.isObject()) {
            labels.fields().forEachRemaining(e -> out.put(e.getKey(), e.getValue().asText()));
        }
        return out;
    }

    private static JsonNode parse(RegistrySession.Reply reply) {
        try {
            JsonNode document = JSON.readTree(reply.body());
            if (!document.isObject()) {
                throw new ImageReadFailure(Category.INVALID_DATA, 200);
            }
            return document;
        } catch (IOException e) {
            // The parser's message can quote the reply, so it is not carried.
            throw new ImageReadFailure(Category.INVALID_DATA, 200);
        }
    }

    static String sha256(byte[] body) {
        try {
            return SHA256 + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is mandatory in every JDK", e);
        }
    }
}
