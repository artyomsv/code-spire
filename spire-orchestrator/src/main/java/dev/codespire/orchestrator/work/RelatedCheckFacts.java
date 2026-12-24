package dev.codespire.orchestrator.work;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Only repository-backed identifiers may cross from a related job into a counted check's evidence. */
final class RelatedCheckFacts {
    private static final Pattern JVM = Pattern.compile("(?:[\\w$]+\\.)*([\\w]+(?:Tests?|IT|Spec))(?:\\$[\\w$]+)?(?:[.#]\\w+:\\d+)?");
    private final Set<String> paths;
    private final Set<String> classes = new HashSet<>();

    static RelatedCheckFacts from(List<String> files) {
        return files == null ? null : new RelatedCheckFacts(files);
    }

    private RelatedCheckFacts(List<String> files) {
        paths = Set.copyOf(files);
        for (String path : files) {
            String file = path.substring(path.lastIndexOf('/') + 1);
            if (file.matches("[\\w]+\\.(java|kt|groovy|scala)")) classes.add(file.substring(0, file.indexOf('.')));
        }
    }

    String verified(String message) {
        String kept = message.lines().map(this::verify).filter(line -> !line.isEmpty()).distinct().collect(Collectors.joining("\n"));
        return kept.isEmpty() ? CheckDiagnostics.UNAVAILABLE : kept;
    }

    private String verify(String line) {
        if (line.endsWith(" FAILED")) {
            String test = line.substring(0, line.length() - " FAILED".length()).split("::", 2)[0];
            if (paths.contains(test)) return test + " FAILED";
            Matcher match = JVM.matcher(test);
            return match.matches() && classes.contains(match.group(1)) ? match.group(1) + " FAILED" : "";
        }
        int colon = line.indexOf(':');
        if (colon < 1 || !paths.contains(line.substring(0, colon))) return "";
        // Exception names are arbitrary identifiers too. Keep the position and fixed diagnostic vocabulary.
        return line.replaceFirst(" [A-Z][A-Za-z]+(?:Error|Exception)$", "");
    }
}
