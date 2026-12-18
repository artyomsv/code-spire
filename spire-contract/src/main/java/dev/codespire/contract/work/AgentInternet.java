package dev.codespire.contract.work;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * What an agent that writes code may open on the internet, as an administrator set it for the repository. Absent (null)
 * everywhere means "as installed": the run behaves as its deployment does without the setting.
 *
 * <p>The hosts become a proxy's filter, so this record checks them itself: nobody after it meets an unchecked one. They
 * never come from the repository, the ticket or a comment.
 *
 * @param hosts bare host names, or {@code *.} before one for every name below it; in {@link Mode#HOSTS} only
 */
public record AgentInternet(Mode mode, List<String> hosts) {

    /** OFF: the model only. HOSTS: the model and the named hosts. OPEN: every public host. */
    public enum Mode { OFF, HOSTS, OPEN }

    public static final int MAX_HOSTS = 50;

    private static final int MAX_HOST_CHARS = 253;

    private static final String LABEL = "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?";

    /** Two labels or more, the last one starting with a letter, which keeps out every spelling of an IP address. */
    private static final Pattern HOST = Pattern.compile("(?:\\*\\.)?(?:" + LABEL + "\\.)+[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?");

    public AgentInternet {
        Objects.requireNonNull(mode, "An internet setting names its mode");
        hosts = hosts == null ? List.of() : hosts.stream().map(AgentInternet::normalised).distinct().sorted().toList();
        if (hosts.stream().anyMatch(host -> !validHost(host)))
            throw new IllegalArgumentException("A listed host is a bare host name, or *. before one");
        if (hosts.size() > MAX_HOSTS) throw new IllegalArgumentException("At most " + MAX_HOSTS + " hosts are listed");
        if ((mode == Mode.HOSTS) == hosts.isEmpty())
            throw new IllegalArgumentException("Hosts are listed in the mode HOSTS, and only there");
    }

    /** Whether the list takes this host, in any case and with space around it. */
    public static boolean validHost(String host) {
        String name = normalised(host);
        return name.length() <= MAX_HOST_CHARS && HOST.matcher(name).matches();
    }

    private static String normalised(String host) {
        return host == null ? "" : host.strip().toLowerCase(Locale.ROOT);
    }
}
