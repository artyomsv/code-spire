package dev.codespire.runworker;

import java.util.Map;
import java.util.regex.Pattern;

/**
 * The names a unit's network policies carry. The API server refuses a policy for one bad name, and then no unit starts, so a
 * bad name is refused at startup. The chart refuses the same at install time (_run-store.tpl): change both together.
 */
final class LabelSyntax {

    private static final int MAX_KEY_PREFIX = 253;

    /** At most 63 characters. */
    private static final String NAME = "[A-Za-z0-9]([-A-Za-z0-9_.]{0,61}[A-Za-z0-9])?";
    private static final String DNS_PART = "[a-z0-9]([-a-z0-9]*[a-z0-9])?";

    private static final Pattern VALUE = Pattern.compile(NAME);
    private static final Pattern KEY = Pattern.compile("(" + DNS_PART + "(\\." + DNS_PART + ")*/)?" + NAME);
    private static final Pattern NAMESPACE = Pattern.compile("[a-z0-9]([-a-z0-9]{0,61}[a-z0-9])?");

    private LabelSyntax() {
    }

    /** Refuses the first label whose key or value is not a valid one, naming {@code variable}. */
    static void requireLabels(Map<String, String> labels, String variable) {
        for (Map.Entry<String, String> label : labels.entrySet()) {
            String key = label.getKey();
            // Without a slash this is -1, and the pattern bounds the name.
            if (!KEY.matcher(key).matches() || key.indexOf('/') > MAX_KEY_PREFIX) {
                throw new IllegalStateException(variable + " holds the key " + key + ", which is not a valid label key.");
            }
            if (!VALUE.matcher(label.getValue()).matches()) {
                throw new IllegalStateException(variable + " holds " + key + "=" + label.getValue()
                        + ", whose value is not a valid label value.");
            }
        }
    }

    /** Refuses a name that no namespace can have, naming {@code variable}. */
    static void requireNamespace(String namespace, String variable) {
        if (!NAMESPACE.matcher(namespace).matches()) {
            throw new IllegalStateException(variable + " is " + namespace + ", which is not a valid namespace name.");
        }
    }
}
