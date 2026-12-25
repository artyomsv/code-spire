package dev.codespire.runtime;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The variables that send a check's downloads through its attempt's proxy. Most tools read the proxy variables. A JVM
 * reads none of them, so Gradle and Maven get the same proxy as system properties through {@code JAVA_TOOL_OPTIONS}.
 *
 * <p>Every JVM prints "Picked up JAVA_TOOL_OPTIONS" on its error output, so that line is in the tail of such a check,
 * and the variable replaces one the image set.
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
        environment.put(JAVA_TOOL_OPTIONS, javaOptions(host, port, "localhost|127.0.0.1"));
        return environment;
    }

    /** The proxy as system properties; {@code http.nonProxyHosts} is what the JDK reads for https too. */
    static String javaOptions(String host, int port, String direct) {
        return "-Dhttp.proxyHost=" + host + " -Dhttp.proxyPort=" + port
                + " -Dhttps.proxyHost=" + host + " -Dhttps.proxyPort=" + port
                + " -Dhttp.nonProxyHosts=" + direct;
    }
}
