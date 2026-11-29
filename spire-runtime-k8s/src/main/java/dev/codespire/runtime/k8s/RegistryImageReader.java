package dev.codespire.runtime.k8s;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.runtime.ImageDescription;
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
 * image's registry ({@link RegistryToken}). A failure names the image and the status, never the reply body.
 */
public final class RegistryImageReader {

    /** One describe makes up to six requests; this bounds all of them together, bodies included. */
    private static final Duration DESCRIBE_DEADLINE = Duration.ofSeconds(90);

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
        this.target = new RegistrySession.Target(Objects.requireNonNull(http, "http"), credentialOrNull,
                Objects.requireNonNull(deadline, "deadline"));
    }

    public ImageDescription describe(String image) {
        ImageReference reference = ImageReference.parse(image);
        RegistrySession session = new RegistrySession(target, reference);
        try {
            RegistrySession.Reply first = session.get(MANIFESTS + reference.reference(), ACCEPT_MANIFESTS);
            String digest = firstDigest(first, reference);
            String pinned = reference.digestPinned() ? image : reference.repositoryAsWritten() + "@" + digest;
            JsonNode manifest = platformManifest(session, parse(first, image), image);
            String configDigest = manifest.path("config").path("digest").asText("");
            if (configDigest.isEmpty()) {
                throw new IllegalStateException("The registry's manifest for " + image + " names no config");
            }
            JsonNode config = parse(fetchByDigest(session, BLOBS + configDigest, image), image);
            return new ImageDescription(pinned, labelsOf(config.path("config").path("Labels")));
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read image " + image + " from its registry ("
                    + e.getClass().getSimpleName() + ")", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Reading image " + image + " from its registry was interrupted", e);
        }
    }

    /**
     * The digest of the first answer is the sha256 of its body; a digest the registry announced, or the one the
     * reference asked for, must be that same value.
     */
    private static String firstDigest(RegistrySession.Reply first, ImageReference reference) {
        String actual = sha256(first.body());
        if (first.digestHeader() != null && !first.digestHeader().equals(actual)) {
            throw new IllegalStateException("The registry's digest for " + reference.named()
                    + " does not match the manifest it sent");
        }
        if (reference.digestPinned() && !reference.reference().equals(actual)) {
            throw new IllegalStateException("The registry's manifest for " + reference.named()
                    + " does not match the digest asked for");
        }
        return actual;
    }

    /** An index leads to its linux/amd64 manifest, fetched by digest; a single manifest is its own. */
    private static JsonNode platformManifest(RegistrySession session, JsonNode top, String image)
            throws IOException, InterruptedException {
        if (!top.has("manifests")) {
            return top;
        }
        return parse(fetchByDigest(session, MANIFESTS + platformManifestDigest(top, image), image), image);
    }

    /** Fetches {@code manifests/<digest>} or {@code blobs/<digest>} and refuses a body whose sha256 is not that digest. */
    private static RegistrySession.Reply fetchByDigest(RegistrySession session, String path, String image)
            throws IOException, InterruptedException {
        String digest = path.substring(path.indexOf('/') + 1);
        if (!digest.startsWith(SHA256)) {
            throw new IllegalStateException("The registry's documents for " + image + " name a digest that is not sha256");
        }
        String accept = path.startsWith(BLOBS) ? ACCEPT_CONFIG : ACCEPT_MANIFESTS;
        RegistrySession.Reply reply = session.get(path, accept);
        if (digest.isEmpty() && !sha256(reply.body()).equals(digest)) {
            throw new IllegalStateException("A registry answer for " + image + " does not match its digest " + digest);
        }
        return reply;
    }

    private static String platformManifestDigest(JsonNode index, String image) {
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
            throw new IllegalStateException("The registry's index for " + image + " lists no manifest");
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

    private static JsonNode parse(RegistrySession.Reply reply, String image) throws IOException {
        try {
            return JSON.readTree(reply.body());
        } catch (IOException e) {
            // The parser's message can quote the reply, so it is not carried.
            throw new IOException("The registry's answer for " + image + " is not JSON");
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
