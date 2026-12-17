package dev.codespire.worker.pipeline;

import dev.codespire.contract.llm.AgentPrompts;
import dev.codespire.contract.review.FailedAgent;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

/**
 * Merges the answers of a review's separate agents into one result (review agents, spec §5, as refined on 2026-12-06):
 * each answer is already capped, so two findings are one when they are on the same path, their line ranges overlap,
 * and they share a category or a rule. The merged finding keeps the higher severity and that finding's category,
 * message and suggestion, the longer scenario, and every agent's name. Ties go to a built-in agent, then the combined
 * call, then a repository agent, then by name. Pure.
 */
final class FindingMerge {

    /** One agent's stored answer; {@code agent} null is the combined call. */
    record AgentAnswer(String agent, ReviewResult result) {
    }

    /** A finding, the rank of the answer it came from and its place in reading order, for the tie-break. */
    private record Ranked(Finding finding, int rank, int seq) {
    }

    /** Most severe first, then the earlier answer, then the earlier finding. */
    private static final Comparator<Ranked> WINNER_FIRST = Comparator
            .comparingInt((Ranked r) -> weight(r.finding()))
            .thenComparingInt(Ranked::rank)
            .thenComparingInt(Ranked::seq);

    private FindingMerge() {
    }

    /** The merged result: findings joined and sorted by path and line, notes unioned, one "Agents" note added. */
    static ReviewResult merge(List<AgentAnswer> answers, List<FailedAgent> failed) {
        List<AgentAnswer> ordered = answers.stream().sorted(BY_AGENT).toList();
        List<List<Ranked>> groups = new ArrayList<>();
        int seq = 0;
        for (int rank = 0; rank < ordered.size(); rank++) {
            for (Finding finding : findingsOf(ordered.get(rank).result())) {
                add(groups, new Ranked(finding, rank, seq++));
            }
        }
        List<Finding> findings = groups.stream().map(FindingMerge::joined).sorted(BY_POSITION).toList();
        List<String> ruleNotes = union(answers, ReviewResult::ruleNotes);
        List<FailedAgent> failures = failed == null ? List.of() : failed;
        ruleNotes.addAll(agentNotes(ordered, failures));
        return new ReviewResult(findings, summaryOf(answers), null,
                answers.stream().anyMatch(a -> a.result().truncated()),
                answers.stream().anyMatch(a -> a.result().degraded()),
                union(answers, ReviewResult::omittedFiles), union(answers, ReviewResult::clippedInputs),
                ruleNotes, union(answers, ReviewResult::inputNotes),
                answers.stream().mapToInt(a -> a.result().unprovenDropped()).sum(),
                answers.stream().mapToInt(a -> a.result().verifyDropped()).sum(), failures, deltaFromOf(answers));
    }

    /**
     * The last reviewed head an agent read the change from (round-aware re-review); null when every agent read its
     * whole change. Agents of one round share the prior head, so the first one named is the head.
     */
    private static String deltaFromOf(List<AgentAnswer> answers) {
        return answers.stream().map(a -> a.result().deltaFrom()).filter(Objects::nonNull).findFirst().orElse(null);
    }

    /** Same path, overlapping line ranges, and the same category or the same rule (neither null). */
    static boolean sameDefect(Finding a, Finding b) {
        if (!Objects.equals(a.path(), b.path()) || !overlap(a.range(), b.range())) {
            return false;
        }
        boolean sameCategory = a.category() != null && a.category() == b.category();
        boolean sameRule = a.rule() != null && a.rule().equals(b.rule());
        return sameCategory || sameRule;
    }

    /**
     * Puts a finding into a group with every group it matches, joining all of them: a group is a set of findings
     * connected by {@link #sameDefect}, so a finding that matches two others joins them, in whatever order they came
     * (review of PR #501, code-quality/M-1).
     */
    private static void add(List<List<Ranked>> groups, Ranked next) {
        List<Ranked> joined = new ArrayList<>(List.of(next));
        Iterator<List<Ranked>> others = groups.iterator();
        while (others.hasNext()) {
            List<Ranked> group = others.next();
            if (group.stream().anyMatch(member -> sameDefect(member.finding(), next.finding()))) {
                joined.addAll(group);
                others.remove();
            }
        }
        groups.add(joined);
    }

    /**
     * One group as one finding: the most severe wins, and on equal severity the earlier answer (built-in, then
     * combined, then repository agent); it keeps its category, message, suggestion and range, takes the longest
     * scenario, the first rule when it has none, and every member's agent names.
     */
    private static Finding joined(List<Ranked> group) {
        List<Ranked> ordered = group.stream().sorted(WINNER_FIRST).toList();
        Finding kept = ordered.getFirst().finding();
        if (ordered.size() == 1) {
            return kept;
        }
        String scenario = kept.scenario();
        String rule = kept.rule();
        String names = kept.agent();
        for (Ranked member : ordered.subList(1, ordered.size())) {
            scenario = longer(scenario, member.finding().scenario());
            rule = rule != null ? rule : member.finding().rule();
            names = agents(names, member.finding().agent());
        }
        return kept.withScenario(scenario).withRule(rule).withAgent(names);
    }

    /** A severity's weight: lower is more severe; a finding with none weighs least. */
    private static int weight(Finding finding) {
        return finding.severity() == null ? Severity.values().length : finding.severity().ordinal();
    }

    private static String longer(String a, String b) {
        if (a == null) {
            return b;
        }
        return b != null && b.length() > a.length() ? b : a;
    }

    /** Every agent name in two tags, each once, sorted, comma-separated; null when neither names one. */
    static String agents(String first, String second) {
        Set<String> names = new TreeSet<>();
        for (String tag : new String[] {first, second}) {
            if (tag == null) {
                continue;
            }
            for (String name : tag.split(",")) {
                if (!name.isBlank()) {
                    names.add(name.strip());
                }
            }
        }
        return names.isEmpty() ? null : String.join(",", names);
    }

    private static boolean overlap(LineRange a, LineRange b) {
        if (a == null || b == null) {
            return false;
        }
        int aStart = Math.min(a.startLine(), a.endLine());
        int aEnd = Math.max(a.startLine(), a.endLine());
        int bStart = Math.min(b.startLine(), b.endLine());
        int bEnd = Math.max(b.startLine(), b.endLine());
        return aStart <= bEnd && bStart <= aEnd;
    }

    /** The "Agents" note: each agent's own finding count in run order, then one line per agent that did not finish. */
    private static List<String> agentNotes(List<AgentAnswer> ordered, List<FailedAgent> failed) {
        List<String> notes = new ArrayList<>();
        if (!ordered.isEmpty()) {
            notes.add(AgentNotes.COUNTS + String.join(", ", ordered.stream()
                    .map(a -> label(a.agent()) + " " + findingsOf(a.result()).size()).toList()) + ".");
        }
        for (FailedAgent agent : failed) {
            notes.add(AgentNotes.ONE_AGENT + agent.agent() + "` did not finish: " + stripPeriod(agent.reason()) + ".");
        }
        return notes;
    }

    private static String label(String agent) {
        return agent == null ? "the combined call" : "`" + agent + "`";
    }

    private static String stripPeriod(String reason) {
        String text = reason == null ? "" : reason.strip();
        return text.endsWith(".") ? text.substring(0, text.length() - 1) : text;
    }

    /** The combined call's summary, else the first answer's. */
    private static String summaryOf(List<AgentAnswer> answers) {
        return answers.stream().filter(a -> a.agent() == null).findFirst()
                .or(() -> answers.stream().findFirst()).map(a -> a.result().summary()).orElse("");
    }

    private static List<String> union(List<AgentAnswer> answers, Function<ReviewResult, List<String>> part) {
        Set<String> all = new LinkedHashSet<>();
        answers.forEach(answer -> all.addAll(part.apply(answer.result())));
        return new ArrayList<>(all);
    }

    private static List<Finding> findingsOf(ReviewResult result) {
        return result.findings() == null ? List.of() : result.findings();
    }

    /** Built-in agents first, in their order, then the combined call, then repository agents by name. */
    private static final Comparator<AgentAnswer> BY_AGENT = Comparator
            .comparingInt((AgentAnswer a) -> rank(a.agent()))
            .thenComparing(a -> a.agent() == null ? "" : a.agent());

    private static int rank(String agent) {
        int builtIn = agent == null ? -1 : AgentPrompts.BUILT_IN_ORDER.indexOf(agent);
        if (builtIn >= 0) {
            return builtIn;
        }
        return agent == null ? AgentPrompts.BUILT_IN_ORDER.size() : AgentPrompts.BUILT_IN_ORDER.size() + 1;
    }

    private static final Comparator<Finding> BY_POSITION = Comparator
            .comparing(Finding::path, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparingInt(f -> f.range() == null ? 0 : f.range().startLine());
}
