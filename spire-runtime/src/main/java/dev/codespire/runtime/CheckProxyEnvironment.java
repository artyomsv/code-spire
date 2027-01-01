package dev.codespire.runtime;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The variables that send a check's downloads through its attempt's proxy. Most tools read the proxy variables. Those that
 * do not get the same proxy in their own way ({@link #ofTools}), and an agent behind a proxy gets that part too.
 *
 * <p>Every JVM prints "Picked up JAVA_TOOL_OPTIONS" on its error output, so that line is in the tail of such a check,
 * and the variable replaces one the image set. Maven 3.9 also warns that its client uses system properties.
 */
public final class CheckProxyEnvironment {

    /** A test server a check starts beside itself is not asked for through the proxy. */
    static final String DIRECT = "localhost,127.0.0.1,::1";
    static final String JAVA_TOOL_OPTIONS = "JAVA_TOOL_OPTIONS";
    private static final List<String> PROXY_NAMES = List.of("HTTP_PROXY", "http_proxy", "HTTPS_PROXY", "https_proxy");

    private CheckProxyEnvironment() {
    }

    /** @param host the proxy's name as the check resolves it */
    public static Map<String, String> of(String host, int port) {
        Map<String, String> environment = new LinkedHashMap<>();
        for (String name : PROXY_NAMES) {
            environment.put(name, "http://" + host + ":" + port);
        }
        environment.put("NO_PROXY", DIRECT);
        environment.put("no_proxy", DIRECT);
        environment.putAll(ofTools(host, port, "localhost|127.0.0.1"));
        return environment;
    }

    /**
     * The same proxy for the tools that read no proxy variable: what runs on a JVM, and Yarn since version 2. Yarn has no list
     * of hosts that go direct, so its requests to this machine go to the proxy too.
     *
     * @param direct the hosts a JVM asks without the proxy, separated by {@code |}
     */
    static Map<String, String> ofTools(String host, int port, String direct) {
        String proxy = "http://" + host + ":" + port;
        return Map.of(JAVA_TOOL_OPTIONS, javaOptions(host, port, direct), "YARN_HTTP_PROXY", proxy, "YARN_HTTPS_PROXY", proxy);
    }

    /**
     * The proxy as system properties; {@code http.nonProxyHosts} is what the JDK reads for https too. The HTTP client of
     * Maven 3.9 reads them only when the last option tells it to.
     */
    private static String javaOptions(String host, int port, String direct) {
        return "-Dhttp.proxyHost=" + host + " -Dhttp.proxyPort=" + port
                + " -Dhttps.proxyHost=" + host + " -Dhttps.proxyPort=" + port
                + " -Dhttp.nonProxyHosts=" + direct
                + " -Daether.connector.http.useSystemProperties=true";
    }
}
