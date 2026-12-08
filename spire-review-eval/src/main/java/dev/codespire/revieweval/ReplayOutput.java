package dev.codespire.revieweval;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import dev.codespire.contract.review.FailedAgent;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.TokenCount;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One head's replay file, {@code runs/<tag>/<pr>-<head7>-1.json}, in the shape score.mjs and the hand matching read
 * ({@code validateAnswer} in lib.mjs): {@code summary} text and a {@code findings} array whose entries carry
 * {@code path}, a positive {@code line}, a {@code severity} and a {@code message}. What only the API replay knows goes
 * under {@code replay}: the depth, every paid call's tokens and cost, and what the product's steps dropped.
 */
final class ReplayOutput {

    private static final ObjectMapper MAPPER = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private ReplayOutput() {
    }

    /**
     * The run's settings that every head's file repeats.
     *
     * @param reasoningEffort the effort every call sent, or null when none was sent
     */
    record Run(EvalOptions options, String modelId, String reasoningEffort) {
    }

    /** The file's content, ending in a line break. */
    static String json(ReviewResult result, Run run, List<MeteredCalls.CallRecord> calls) {
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("summary", result.summary() == null ? "" : result.summary());
        answer.put("findings", findings(result).stream().map(ReplayOutput::finding).toList());
        answer.put("replay", replay(result, run, calls));
        try {
            return MAPPER.writeValueAsString(answer) + "\n";
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not write the replay file", e);
        }
    }

    static List<Finding> findings(ReviewResult result) {
        return result.findings() == null ? List.of() : result.findings();
    }

    /** A finding as the model's answer shapes it; absent parts are left out. */
    static Map<String, Object> finding(Finding finding) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("path", finding.path());
        out.put("line", finding.range().startLine());
        out.put("endLine", finding.range().endLine());
        out.put("severity", finding.severity().name());
        putIfPresent(out, "category", finding.category() == null ? null : finding.category().name());
        out.put("message", finding.message());
        putIfPresent(out, "suggestion", finding.suggestion());
        putIfPresent(out, "rule", finding.rule());
        putIfPresent(out, "scenario", finding.scenario());
        putIfPresent(out, "agent", finding.agent());
        return out;
    }

    private static Map<String, Object> replay(ReviewResult result, Run run, List<MeteredCalls.CallRecord> calls) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("path", "api");
        out.put("depth", run.options().depth().name().toLowerCase(java.util.Locale.ROOT));
        out.put("providerType", run.options().endpoint().type());
        out.put("model", run.modelId());
        out.put("verify", run.options().verify());
        out.put("reasoningEffort", run.reasoningEffort());
        out.put("reasoningEffortFrom", run.options().reasoningEffort() == null ? "catalog" : "input");
        out.put("calls", calls.stream().map(ReplayOutput::call).toList());
        out.put("costMillicents", totalCost(calls));
        out.put("degraded", result.degraded());
        out.put("truncated", result.truncated());
        out.put("omittedFiles", result.omittedFiles());
        out.put("unprovenDropped", result.unprovenDropped());
        out.put("verifyDropped", result.verifyDropped());
        out.put("failedAgents", result.failedAgents().stream().map(ReplayOutput::failedAgent).toList());
        out.put("ruleNotes", result.ruleNotes());
        out.put("inputNotes", result.inputNotes());
        return out;
    }

    private static Map<String, Object> call(MeteredCalls.CallRecord record) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("call", record.call());
        out.put("failed", record.failed());
        Map<String, Integer> tokens = new LinkedHashMap<>();
        if (record.usage() != null) {
            for (TokenCount count : record.usage().counts()) {
                tokens.merge(count.type().name(), count.tokens(), Integer::sum);
            }
        }
        out.put("tokens", tokens);
        out.put("costMillicents", record.costMillicents());
        putIfPresent(out, "note", record.note());
        return out;
    }

    private static Map<String, Object> failedAgent(FailedAgent failed) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("agent", failed.agent());
        out.put("reason", failed.reason());
        return out;
    }

    /** The head's cost, or null when any call's cost is unknown. */
    static Long totalCost(List<MeteredCalls.CallRecord> calls) {
        long total = 0;
        for (MeteredCalls.CallRecord record : calls) {
            if (record.costMillicents() == null) {
                return null;
            }
            total += record.costMillicents();
        }
        return total;
    }

    private static void putIfPresent(Map<String, Object> out, String key, String value) {
        if (value != null && !value.isEmpty()) {
            out.put(key, value);
        }
    }
}
