package dev.codespire.objectstore;

import java.util.List;
import java.util.regex.Pattern;

/** The rules of a region, a bucket and a prefix. */
final class LocationRules {

    private static final int MAX_PREFIX = 200;

    private static final Pattern REGION = Pattern.compile("[A-Za-z0-9]([A-Za-z0-9-]{0,62}[A-Za-z0-9])?");

    private static final Pattern BUCKET = Pattern.compile("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]");

    private static final Pattern IPV4_FORM = Pattern.compile("\\d+\\.\\d+\\.\\d+\\.\\d+");

    /**
     * Beginnings and ends that S3 keeps for itself ("General purpose bucket naming rules" of the S3 user guide). The
     * client library reads some of the ends as another kind of bucket and then calls other addresses.
     */
    private static final List<String> RESERVED_STARTS = List.of("xn--", "sthree-", "amzn-s3-demo-");

    private static final List<String> RESERVED_ENDS =
            List.of("-s3alias", "--ol-s3", ".mrap", "--x-s3", "--table-s3");

    /** Characters that mean nothing special in a link or in a bucket policy, where * and ? are wildcards. */
    private static final Pattern PREFIX = Pattern.compile("[A-Za-z0-9._=/-]*");

    private LocationRules() {
    }

    static String region(String typed) {
        String region = typed == null ? "" : typed.strip();
        if (region.isEmpty()) {
            return StoreLocation.DEFAULT_REGION;
        }
        if (!REGION.matcher(region).matches()) {
            throw new InvalidStoreException("The region may have only letters, digits and hyphens.");
        }
        return region;
    }

    static String bucket(String typed) {
        String bucket = typed == null ? "" : typed.strip();
        if (!BUCKET.matcher(bucket).matches() || bucket.contains("..")) {
            throw new InvalidStoreException("The bucket name must have 3 to 63 characters: small letters, digits, dots"
                    + " and hyphens, with a letter or a digit at both ends.");
        }
        if (IPV4_FORM.matcher(bucket).matches()) {
            throw new InvalidStoreException("The bucket name must not look like an IP address.");
        }
        if (RESERVED_STARTS.stream().anyMatch(bucket::startsWith) || RESERVED_ENDS.stream().anyMatch(bucket::endsWith)) {
            throw new InvalidStoreException("The bucket name begins or ends in a way that S3 keeps for itself.");
        }
        return bucket;
    }

    static String pathPrefix(String typed) {
        String given = typed == null ? "" : typed.strip();
        if (given.startsWith("/")) {
            throw new InvalidStoreException("The path must not start with a slash.");
        }
        String prefix = withoutSlashAtTheEnd(given);
        if (prefix.length() > MAX_PREFIX) {
            throw new InvalidStoreException("The path is longer than " + MAX_PREFIX + " characters.");
        }
        if (!PREFIX.matcher(prefix).matches()) {
            throw new InvalidStoreException("The path may have only letters, digits and these characters: . _ = - /");
        }
        if (prefix.contains("..") || ("/" + prefix + "/").contains("/./") || prefix.contains("//")) {
            throw new InvalidStoreException("The path must not have two dots, a single dot or an empty part.");
        }
        return prefix;
    }

    static String withoutSlashAtTheEnd(String path) {
        int end = path.length();
        while (end > 0 && path.charAt(end - 1) == '/') {
            end--;
        }
        return path.substring(0, end);
    }
}
