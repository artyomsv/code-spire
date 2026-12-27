package dev.codespire.objectstore;

/**
 * Where objects are kept: one prefix in one bucket. The values are checked and brought to their normal form here, so
 * no location that breaks a rule can exist. Two locations are equal when all five values are, the region and the path style
 * too. The place itself is only the endpoint, the bucket and the prefix.
 *
 * @param endpoint   {@code https://host[:port][/path]}: lower-case scheme and host, no default port, no slash at the end.
 *                   {@code http://} is accepted, and then every call is refused unless the address is private
 * @param region     never empty; {@value #DEFAULT_REGION} when none was given
 * @param pathPrefix empty, or segments with no slash at either end
 * @param pathStyle  whether the bucket is in the path of the address, not in its host name
 */
public record StoreLocation(String endpoint, String region, String bucket, String pathPrefix, boolean pathStyle) {

    public static final String DEFAULT_REGION = "us-east-1";

    private static final String PLAIN_HTTP = "http://";

    /** @throws InvalidStoreException when a value breaks a rule */
    public StoreLocation {
        endpoint = EndpointRules.normal(endpoint);
        region = LocationRules.region(region);
        bucket = LocationRules.bucket(bucket);
        pathPrefix = LocationRules.pathPrefix(pathPrefix);
    }

    /** Whether the connection is not encrypted, so only a private address may be called. */
    public boolean isPlainHttp() {
        return endpoint.startsWith(PLAIN_HTTP);
    }

    /** Whether both name the same bucket at the same address. The path and the way to call it may differ. */
    public boolean isSameBucket(StoreLocation other) {
        return endpoint.equals(other.endpoint) && bucket.equals(other.bucket);
    }

    /** The key of an object in the bucket. An empty prefix adds no slash in front. */
    public String objectKey(String name) {
        if (name == null || name.isBlank() || name.startsWith("/")) {
            throw new IllegalArgumentException("an object needs a name with no slash in front");
        }
        return pathPrefix.isEmpty() ? name : pathPrefix + "/" + name;
    }
}
