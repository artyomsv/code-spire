package dev.codespire.objectstore;

import org.apache.hc.client5.http.DnsResolver;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.http.apache5.Apache5HttpClient;
import software.amazon.awssdk.http.apache5.ProxyConfiguration;
import software.amazon.awssdk.profiles.ProfileFile;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.retries.DefaultRetryStrategy;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.net.URI;
import java.time.Duration;

/**
 * Builds the client library's two objects so that they use what they are given and nothing of the machine: not its AWS
 * keys, profile or region, and not its proxy.
 *
 * <p>No proxy, because a proxy looks the name up itself, and then {@link AddressGuard} would check the address of the
 * proxy and not that of the store.
 */
final class S3Clients {

    private static final Duration CONNECT_LIMIT = Duration.ofSeconds(5);

    private static final Duration READ_LIMIT = Duration.ofSeconds(10);

    /** For one whole call, the name lookup and a slow answer included. */
    private static final Duration CALL_LIMIT = Duration.ofSeconds(15);

    private S3Clients() {
    }

    static S3Client client(StoreConnection connection, HostLookup lookup) {
        StoreLocation location = connection.location();
        return S3Client.builder()
                .region(Region.of(location.region()))
                .endpointOverride(URI.create(location.endpoint()))
                .forcePathStyle(location.pathStyle())
                .dualstackEnabled(false)
                .fipsEnabled(false)
                .disableS3ExpressSessionAuth(true)
                .credentialsProvider(givenKeys(connection.keys()))
                // Since 2.30 the library adds a checksum of its own by default, which some stores refuse.
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                // Over http:// the body would be sent in signed chunks, which not every store reads.
                .serviceConfiguration(S3Configuration.builder().chunkedEncodingEnabled(false).build())
                .overrideConfiguration(limits())
                .httpClientBuilder(http(new AddressGuard(location.isPlainHttp(), lookup)))
                .build();
    }

    /** The same address, region and path style as {@link #client}: a link signed for another host is refused. */
    static S3Presigner signer(StoreConnection connection) {
        StoreLocation location = connection.location();
        return S3Presigner.builder()
                .region(Region.of(location.region()))
                .endpointOverride(URI.create(location.endpoint()))
                .dualstackEnabled(false)
                .fipsEnabled(false)
                .disableS3ExpressSessionAuth(true)
                .credentialsProvider(givenKeys(connection.keys()))
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(location.pathStyle()).build())
                .build();
    }

    private static StaticCredentialsProvider givenKeys(StoreKeys keys) {
        return StaticCredentialsProvider.create(AwsBasicCredentials.create(keys.accessKey(), keys.secretKey()));
    }

    /** One attempt: the caller decides whether to ask again, and a Test button must not wait for hidden ones. */
    private static ClientOverrideConfiguration limits() {
        return ClientOverrideConfiguration.builder()
                .retryStrategy(DefaultRetryStrategy.doNotRetry())
                .apiCallTimeout(CALL_LIMIT)
                .defaultProfileFile(ProfileFile.aggregator().build())
                .build();
    }

    /** The library's Apache client follows no redirect and tries no call twice; it has no switch for either. */
    private static Apache5HttpClient.Builder http(DnsResolver guard) {
        return Apache5HttpClient.builder()
                .connectionTimeout(CONNECT_LIMIT)
                .socketTimeout(READ_LIMIT)
                .dnsResolver(guard)
                .proxyConfiguration(ProxyConfiguration.builder()
                        .useSystemPropertyValues(false)
                        .useEnvironmentVariableValues(false)
                        .build());
    }
}
