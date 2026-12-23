package dev.codespire.runworker;

import java.util.List;
import java.util.regex.Pattern;

/**
 * The extra blocks a unit's proxy may reach. They exist for a forge on a private address, so a block inside a private
 * range is the point; a block that covers a whole private range, or every address, is refused at startup: it would open
 * the cluster's own networks to the pod that fetches untrusted code.
 */
final class AllowedCidrs {

    private static final int IPV4_BITS = 32;

    /** A plain whole number: no sign, no space, and no leading zero, which some readers take as octal. */
    private static final Pattern NUMBER = Pattern.compile("0|[1-9][0-9]{0,8}");

    /** Link-local (cloud metadata answers on 169.254.169.254) and loopback: no forge lives there. */
    private static final List<String> NEVER_ALLOWED = List.of("169.254.0.0/16", "127.0.0.0/8");

    private AllowedCidrs() {
    }

    /**
     * Refuses the first block that is malformed, is IPv6 (the unit policies carry IPv4 blocks only), covers every
     * address, lies inside link-local or loopback, or contains one of {@code privateRanges}.
     *
     * @param variable the setting the blocks come from, named in every refusal
     */
    static void requireNarrow(List<String> blocks, List<String> privateRanges, String variable) {
        requireWellFormed(blocks, variable);
        for (String block : blocks) {
            if (prefixOf(block, variable) == 0) {
                throw refusal(variable, block, "allows every address");
            }
            for (String range : NEVER_ALLOWED) {
                if (contains(range, block, variable)) {
                    throw refusal(variable, block, "lies inside " + range + ", which a unit may never reach");
                }
            }
            for (String range : privateRanges) {
                if (contains(block, range, variable)) {
                    throw refusal(variable, block, "contains the whole private range " + range);
                }
            }
        }
    }

    /**
     * Refuses the first block that is not a well-formed IPv4 CIDR. The denied blocks go into the {@code except} list
     * of the proxy policy's {@code 0.0.0.0/0} block, and the API server rejects that policy, on every unit, for a
     * malformed or IPv6 entry; so a typo is refused at startup instead.
     *
     * @param variable the setting the blocks come from, named in every refusal
     */
    static void requireWellFormed(List<String> blocks, String variable) {
        for (String block : blocks) {
            if (block.contains(":")) {
                throw refusal(variable, block, "is an IPv6 block, and the unit policies allow IPv4 blocks only");
            }
            int prefix = prefixOf(block, variable);
            if (prefix < 0 || prefix > IPV4_BITS) {
                throw refusal(variable, block, "has a prefix length outside 0 to 32");
            }
            address(block, variable);
        }
    }

    /** True when {@code outer} holds every address of {@code inner}: it is no longer, and they share its prefix. */
    private static boolean contains(String outer, String inner, String variable) {
        int outerPrefix = prefixOf(outer, variable);
        if (outerPrefix > prefixOf(inner, variable)) {
            return false;
        }
        long mask = outerPrefix == 0 ? 0 : (0xFFFFFFFFL << (IPV4_BITS - outerPrefix)) & 0xFFFFFFFFL;
        return (address(outer, variable) & mask) == (address(inner, variable) & mask);
    }

    private static int prefixOf(String block, String variable) {
        int slash = block.indexOf('/');
        if (slash < 0) {
            throw refusal(variable, block, "is not a CIDR block (address/prefix)");
        }
        String prefix = block.substring(slash + 1);
        if (!NUMBER.matcher(prefix).matches()) {
            throw refusal(variable, block, "has a prefix length that is not a plain whole number");
        }
        return Integer.parseInt(prefix);
    }

    private static long address(String block, String variable) {
        // -1 keeps an empty last part, so 10.20.30.40. has five parts and is refused.
        String[] octets = block.substring(0, block.indexOf('/')).split("\\.", -1);
        if (octets.length != 4) {
            throw refusal(variable, block, "is not an IPv4 block");
        }
        long value = 0;
        for (String octet : octets) {
            if (!NUMBER.matcher(octet).matches() || Integer.parseInt(octet) > 255) {
                throw refusal(variable, block, "is not an IPv4 block");
            }
            value = (value << 8) | Integer.parseInt(octet);
        }
        return value;
    }

    private static IllegalStateException refusal(String variable, String block, String problem) {
        return new IllegalStateException(variable + " holds " + block + ", which " + problem
                + ". Name IPv4 blocks as address/prefix, such as 192.0.2.10/32.");
    }
}
