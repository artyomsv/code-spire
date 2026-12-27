package dev.codespire.objectstore;

import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;

/**
 * A real S3-compatible server for tests: SeaweedFS (Apache-2.0), which checks every signature and the rights of a key.
 * Not MinIO, whose repository is archived.
 *
 * <p>A test reaches it at the container's own address in Docker's network, because a store on loopback is refused. That
 * works where the containers run on the same Linux machine, as in CI; it does not on Docker Desktop.
 */
public final class S3TestServer implements AutoCloseable {

    /** Pinned by digest. Every test that needs a real store uses this one. */
    public static final String IMAGE = "chrislusf/seaweedfs:4.58"
            + "@sha256:f26673b1a6c7545d8b68f70513ebe07b71d2c5d1173357039e5b679bcb5ea168";

    public static final String BUCKET = "test-builds";

    /** May read, write, delete and list in {@link #BUCKET}: what the guide in deploy/README.md gives a key. */
    public static final StoreKeys BUILDS_KEYS = new StoreKeys("TEST-BUILDS-KEY", "TEST-SECRET-NOT-REAL-BUILDS");

    /** May do the same in every bucket, so a wrong bucket name is told from a right that is missing. */
    public static final StoreKeys ANY_BUCKET_KEYS = new StoreKeys("TEST-ANY-KEY", "TEST-SECRET-NOT-REAL-ANY");

    private static final StoreKeys ADMIN_KEYS = new StoreKeys("TEST-ADMIN-KEY", "TEST-SECRET-NOT-REAL-ADMIN");

    private static final int PORT = 8333;

    private static final Duration START_LIMIT = Duration.ofMinutes(2);

    private static final Duration PAUSE = Duration.ofMillis(500);

    /** A small object can be kept beside its name, so it would not show that the storage is back. */
    private static final int TOO_LARGE_FOR_THE_NAMES = 64 * 1024;

    private static final String RIGHTS_FILE = "/etc/seaweedfs/s3.json";

    private final GenericContainer<?> server;

    private S3TestServer(GenericContainer<?> server) {
        this.server = server;
    }

    /** Starts the server and makes the bucket. */
    public static S3TestServer start() {
        return started(server());
    }

    /** The same in this network of Docker, for a test whose store is called by containers of that network too. */
    public static S3TestServer start(String network) {
        return started(server().withNetworkMode(network));
    }

    private static GenericContainer<?> server() {
        return new GenericContainer<>(DockerImageName.parse(IMAGE))
                .withCommand("server", "-s3", "-s3.config=" + RIGHTS_FILE, "-ip.bind=0.0.0.0",
                        "-s3.autoCreateBucket=false")
                .withCopyToContainer(Transferable.of(rights()), RIGHTS_FILE)
                .withExposedPorts(PORT)
                .waitingFor(Wait.forHttp("/healthz").forPort(PORT).withStartupTimeout(START_LIMIT));
    }

    private static S3TestServer started(GenericContainer<?> container) {
        container.start();
        S3TestServer started = new S3TestServer(container);
        try {
            started.makeBucket();
            return started;
        } catch (RuntimeException e) {
            try (started) {
                throw new IllegalStateException("the S3 test server did not take the bucket. Its log:\n" + logOf(container),
                        e);
            }
        }
    }

    /** Never throws: the reason why the bucket was not taken matters more than the log. */
    private static String logOf(GenericContainer<?> container) {
        try {
            return container.getLogs();
        } catch (RuntimeException unreadable) {
            return "(not readable: " + unreadable + ")";
        }
    }

    /** The address in Docker's network. */
    public String endpoint() {
        String address = server.getContainerInfo().getNetworkSettings().getNetworks().values().iterator().next()
                .getIpAddress();
        return "http://" + address + ":" + PORT;
    }

    public StoreConnection connection(String bucket, StoreKeys keys) {
        return new StoreConnection(new StoreLocation(endpoint(), "", bucket, "TEST/builds", true), keys);
    }

    /** From here it takes a connection and says nothing, as a store that hangs. Its objects stay. */
    public void pause() {
        DockerClientFactory.lazyClient().pauseContainerCmd(server.getContainerId()).exec();
    }

    /** Ends when it takes and gives an object again: that it answers at all does not show that. */
    public void resume() {
        DockerClientFactory.lazyClient().unpauseContainerCmd(server.getContainerId()).exec();
        try (S3Client admin = admin()) {
            Instant end = Instant.now().plus(START_LIMIT);
            while (!isWhole(admin, end)) {
                waitABit();
            }
        }
    }

    private static boolean isWhole(S3Client admin, Instant end) {
        byte[] sent = new byte[TOO_LARGE_FOR_THE_NAMES];
        try {
            admin.putObject(request -> request.bucket(BUCKET).key("TEST-resumed"), RequestBody.fromBytes(sent));
            int given = admin.getObjectAsBytes(request -> request.bucket(BUCKET).key("TEST-resumed")).asByteArray().length;
            if (given != sent.length && Instant.now().isAfter(end)) {
                throw new IllegalStateException("the S3 test server gave " + given + " bytes of an object of " + sent.length);
            }
            return given == sent.length;
        } catch (SdkException e) {
            if (Instant.now().isAfter(end)) {
                throw e;
            }
            return false;
        }
    }

    @Override
    public void close() {
        server.stop();
    }

    /** The server answers before its storage takes a write, so this asks until one write went through. */
    private void makeBucket() {
        try (S3Client admin = admin()) {
            Instant end = Instant.now().plus(START_LIMIT);
            while (!isMade(admin, end)) {
                waitABit();
            }
        }
    }

    private static boolean isMade(S3Client admin, Instant end) {
        try {
            if (admin.listBuckets().buckets().stream().noneMatch(found -> found.name().equals(BUCKET))) {
                admin.createBucket(request -> request.bucket(BUCKET));
            }
            admin.putObject(request -> request.bucket(BUCKET).key("TEST-ready"),
                    RequestBody.fromString("ready"));
            return true;
        } catch (SdkException e) {
            if (Instant.now().isAfter(end)) {
                throw e;
            }
            return false;
        }
    }

    private S3Client admin() {
        return S3Client.builder()
                .region(Region.US_EAST_1)
                .endpointOverride(URI.create("http://" + server.getHost() + ":" + server.getMappedPort(PORT)))
                .forcePathStyle(true)
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(ADMIN_KEYS.accessKey(), ADMIN_KEYS.secretKey())))
                .build();
    }

    private static void waitABit() {
        try {
            Thread.sleep(PAUSE);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while the S3 test server started", e);
        }
    }

    private static String rights() {
        String inBucket = "\"Read:" + BUCKET + "\",\"Write:" + BUCKET + "\",\"List:" + BUCKET + "\"";
        return "{\"identities\":["
                + identity("admin", ADMIN_KEYS, "\"Admin\",\"Read\",\"Write\",\"List\"") + ","
                + identity("any", ANY_BUCKET_KEYS, "\"Read\",\"Write\",\"List\"") + ","
                + identity("builds", BUILDS_KEYS, inBucket) + "]}";
    }

    private static String identity(String name, StoreKeys keys, String actions) {
        return "{\"name\":\"" + name + "\",\"credentials\":[{\"accessKey\":\"" + keys.accessKey()
                + "\",\"secretKey\":\"" + keys.secretKey() + "\"}],\"actions\":[" + actions + "]}";
    }
}
