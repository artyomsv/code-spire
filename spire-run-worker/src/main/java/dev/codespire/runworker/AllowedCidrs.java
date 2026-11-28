package dev.codespire.runworker;

import java.util.List;

/**
 * The extra blocks a unit's proxy may reach. They exist for a forge on a private address, so a block inside a private
 * range is the point; a block that covers a whole private range, or every address, is refused at startup: it would open
 * the cluster's own networks to the pod that fetches untrusted code.
 */
final class AllowedCidrs {

    private static final int IPV4_BITS = 32;

    private AllowedCidrs() {
    }

    /**
     * Refuses the first block that is malformed, is IPv6 (the unit policies carry IPv4 blocks only), covers every
     * address, or contains one of {@code privateRanges}.
     *
     * @param variable the setting the blocks come from, named in every refusal
     */
    static void requireNarrow(List<String> blocks, List<String> privateRanges, String variable) {
        for (String block : blocks) {
            if (block.contains(":")) {
                throw refusal(variable, block, "is an IPv6 block, and the unit policies allow IPv4 blocks only");
            }
            int prefix = prefixOf(block, variable);
            if (prefix < 0 || prefix > IPV4_BITS) {
                throw refusal(variable, block, "has a prefix length outside 0 to 32");
            }
            address(block, variable);
            if (prefix == 0) {
                throw refusal(variable, block, "allows every address");
            }
            for (String range : privateRanges) {
                if (contains(block, range, variable)) {
                    throw refusal(variable, block, "contains the whole private range " + range);
                }
            }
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
        try {
            return Integer.parseInt(block.substring(slash + 1).strip());
        } catch (NumberFormatException e) {
            throw refusal(variable, block, "has no numeric prefix length");
        }
    }

    private static long address(String block, String variable) {
        String[] octets = block.substring(0, block.indexOf('/')).strip().split("\\.");
        if (octets.length != 4) {
            throw refusal(variable, block, "is not an IPv4 block");
        }
        long value = 0;
        for (String octet : octets) {
            try {
                int part = Integer.parseInt(octet);
                if (part < 0 || part > 255) {
                    throw refusal(variable, block, "is not an IPv4 block");
                }
                value = (value << 8) | part;
            } catch (NumberFormatException e) {
                throw refusal(variable, block, "is not an IPv4 block");
            }
        }
        return value;
    }

    private static IllegalStateException refusal(String variable, String block, String problem) {
        return new IllegalStateException(variable + " holds " + block + ", which " + problem
                + ". Name only the narrow block of the forge the units fetch from, such as its /32.");
    }
}
