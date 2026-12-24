package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.events.CollectionStartEvent;
import org.yaml.snakeyaml.events.Event;
import org.yaml.snakeyaml.events.NodeEvent;
import org.yaml.snakeyaml.events.ScalarEvent;

import java.io.StringReader;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Recognize one closed form of Actions result aggregation. Never interpret expressions or shell. */
final class GitHubWorkflowSummary {
    static final int LIMIT = 128 * 1024;
    private static final String SHARD = "${{ matrix.shard }}";
    private static final List<String> SCRIPT = List.of(
            "echo \"results: $RESULTS\"",
            "for result in $RESULTS; do",
            "[ \"$result\" = success ] || exit 1",
            "done");

    private GitHubWorkflowSummary() {}

    static Set<String> causes(String text, List<JsonNode> rows, JsonNode original) {
        try {
            JsonNode root = parse(text);
            if (root.has("env") || root.has("defaults")) return Set.of();
            JsonNode jobs = root.path("jobs");
            Map<String, String> names = names(jobs);
            String summary = names.get(original.path("name").textValue());
            if (summary == null || rows.size() != names.size()) return Set.of();
            JsonNode candidate = jobs.path(summary);
            if (!pure(candidate, original)) return Set.of();
            Set<String> needs = new HashSet<>();
            for (JsonNode need : candidate.path("needs")) {
                if (!need.isTextual() || !jobs.has(need.textValue()) || !needs.add(need.textValue())
                        || jobs.path(need.textValue()).has("continue-on-error")) return Set.of();
            }
            return dependencies(rows, names, needs);
        } catch (RuntimeException unsupported) {
            return Set.of();
        }
    }

    private static Set<String> dependencies(List<JsonNode> rows, Map<String, String> names, Set<String> needs) {
        Set<String> failed = new HashSet<>();
        for (JsonNode row : rows) {
            String job = names.remove(row.path("name").textValue());
            if (job == null) return Set.of();
            if (!needs.contains(job)) continue;
            if (!"completed".equals(row.path("status").textValue())) return Set.of();
            String result = row.path("conclusion").textValue();
            if ("failure".equals(result)) failed.add(row.path("id").asText());
            else if (!"success".equals(result)) return Set.of();
        }
        return failed;
    }

    private static boolean pure(JsonNode job, JsonNode row) {
        if (!only(job, "needs", "name", "if", "steps", "runs-on", "timeout-minutes")
                || !job.path("needs").isArray() || !"always()".equals(job.path("if").textValue())
                || !"ubuntu-latest".equals(job.path("runs-on").textValue())
                || !job.path("steps").isArray() || job.path("steps").size() != 1) return false;
        JsonNode step = job.path("steps").path(0);
        String name = step.path("name").asText("");
        return only(step, "name", "env", "run") && literal(name)
                && only(step.path("env"), "RESULTS")
                && "${{ join(needs.*.result, ' ') }}".equals(step.path("env").path("RESULTS").textValue())
                && SCRIPT.equals(step.path("run").asText("").lines().map(line -> line.replaceFirst("^[ \\t]+", "")).toList())
                && failedStep(row.path("steps"), name);
    }

    private static boolean failedStep(JsonNode steps, String name) {
        if (!steps.isArray() || name.equals("Set up job") || name.equals("Complete job")) return false;
        int failures = 0;
        for (JsonNode step : steps) {
            if (!"completed".equals(step.path("status").textValue())) return false;
            if ("success".equals(step.path("conclusion").textValue())) {
                String phase = step.path("name").asText("");
                if (!phase.equals("Set up job") && !phase.equals("Complete job")) return false;
                continue;
            }
            if (!"failure".equals(step.path("conclusion").textValue())
                    || !name.equals(step.path("name").textValue())) return false;
            failures++;
        }
        return failures == 1;
    }

    /** A bijection over the entire listing prevents a computed or duplicate name shadowing a dependency. */
    private static Map<String, String> names(JsonNode jobs) {
        Map<String, String> names = new HashMap<>();
        Set<String> ids = new HashSet<>();
        for (Map.Entry<String, JsonNode> entry : jobs.properties()) {
            String id = entry.getKey();
            JsonNode job = entry.getValue();
            if (!id.matches("[a-zA-Z_][a-zA-Z_0-9-]*") || !ids.add(id.toLowerCase(Locale.ROOT))
                    || !job.isObject() || job.has("uses")) throw new IllegalArgumentException();
            String name = job.has("name") ? job.path("name").asText("") : id;
            if (name.length() > 256) throw new IllegalArgumentException();
            if (job.has("strategy")) shards(names, entry, name);
            else add(names, name, id);
        }
        return names;
    }

    private static void shards(Map<String, String> names, Map.Entry<String, JsonNode> entry, String name) {
        JsonNode strategy = entry.getValue().path("strategy");
        JsonNode matrix = strategy.path("matrix");
        JsonNode shards = matrix.path("shard");
        if (!only(strategy, "matrix", "fail-fast") || !only(matrix, "shard") || !name.contains(SHARD)
                || !shards.isArray() || shards.isEmpty() || shards.size() > 256) throw new IllegalArgumentException();
        for (JsonNode shard : shards) {
            if (!shard.asText("").matches("[1-9][0-9]{0,3}")) throw new IllegalArgumentException();
            add(names, name.replace(SHARD, shard.textValue()), entry.getKey());
        }
    }

    private static void add(Map<String, String> names, String name, String id) {
        if (!literal(name) || names.size() >= 300 || names.put(name, id) != null) throw new IllegalArgumentException();
    }

    private static boolean literal(String name) {
        return !name.isBlank() && !name.contains("${{");
    }

    private static boolean only(JsonNode node, String... allowed) {
        Set<String> keys = Set.of(allowed);
        return node.isObject() && node.properties().stream().allMatch(entry -> keys.contains(entry.getKey()));
    }

    /** Read syntax events only. No object construction, aliases, merges, tags or duplicate keys. */
    private static JsonNode parse(String text) {
        if (text.length() > LIMIT) throw new IllegalArgumentException();
        LoaderOptions options = new LoaderOptions();
        options.setCodePointLimit(LIMIT);
        Iterator<Event> events = new Yaml(options).parse(new StringReader(text)).iterator();
        if (!events.next().is(Event.ID.StreamStart) || !events.next().is(Event.ID.DocumentStart))
            throw new IllegalArgumentException();
        JsonNode root = tree(events, events.next(), 0);
        if (!events.next().is(Event.ID.DocumentEnd) || !events.next().is(Event.ID.StreamEnd))
            throw new IllegalArgumentException();
        return root;
    }

    private static JsonNode tree(Iterator<Event> events, Event start, int depth) {
        if (depth > 32 || !(start instanceof NodeEvent node) || node.getAnchor() != null)
            throw new IllegalArgumentException();
        if (start instanceof ScalarEvent scalar && scalar.getTag() == null)
            return JsonNodeFactory.instance.textNode(scalar.getValue());
        if (!(start instanceof CollectionStartEvent collection) || collection.getTag() != null)
            throw new IllegalArgumentException();
        if (start.is(Event.ID.SequenceStart)) {
            ArrayNode array = JsonNodeFactory.instance.arrayNode();
            for (Event item = events.next(); !item.is(Event.ID.SequenceEnd); item = events.next())
                array.add(tree(events, item, depth + 1));
            return array;
        }
        ObjectNode object = JsonNodeFactory.instance.objectNode();
        for (Event item = events.next(); !item.is(Event.ID.MappingEnd); item = events.next()) {
            String key = tree(events, item, depth + 1).textValue();
            if (key == null || key.equals("<<") || object.has(key)) throw new IllegalArgumentException();
            object.set(key, tree(events, events.next(), depth + 1));
        }
        return object;
    }
}
