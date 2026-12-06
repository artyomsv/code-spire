package dev.codespire.worker.pipeline;

import dev.codespire.contract.event.IntegrationEvent.HarnessReviewGenerated;
import dev.codespire.contract.event.IntegrationEvent.HarnessReviewPrepared;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.HarnessReviewInputs;
import dev.codespire.contract.review.ReviewRunBinding;
import dev.codespire.contract.review.Severity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.COMMIT;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.REVIEW_ID;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.ROUND;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.answer;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.finish;
import static dev.codespire.worker.pipeline.HarnessReviewWorkerFixture.prepareReview;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Rule files on the harness path (review quality increment 4a): delivered as inputs, and their notes reach the result. */
class HarnessRulesTest {

    private HarnessReviewWorkerFixture fx;

    @BeforeEach
    void setUp() {
        fx = new HarnessReviewWorkerFixture();
    }

    private String remembered() {
        return fx.idempotency.postedFor(REVIEW_ID, COMMIT).get(HarnessRules.rulesKey(ROUND));
    }

    @Test
    void aRuleFileIsItsOwnInputAndNotPartOfTheContext() throws Exception {
        fx.worker.prepare(prepareReview(fx.contextRef(new ContextItem(ContextItem.RULE, ".codespire.d/java.md",
                "- TEST-RULE never log a token", null))));

        HarnessReviewInputs inputs = fx.last(HarnessReviewPrepared.class).inputs();
        String rules = text(inputs, "rules-java.md");
        assertTrue(rules != null && rules.contains("TEST-RULE never log a token"), String.valueOf(rules));
        assertTrue(rules.startsWith("# Rule file from the target branch"), rules);
        assertTrue(rules.contains("BEGIN_UNTRUSTED_DATA\nSource: .codespire.d/java.md\n"), "the name is inside the fence");
        assertFalse(text(inputs, HarnessReviewInputs.CONTEXT).contains("TEST-RULE"), "rules are not context");
        assertNull(remembered(), "nothing to say, nothing stored");
    }

    @Test
    void aFileNotDeliveredIsRememberedAndNamedOnTheResult() throws Exception {
        fx.worker.prepare(prepareReview(fx.contextRef(new ContextItem(ContextItem.RULE_NOT_DELIVERED,
                ".codespire.d/huge.md", "not read: a rule file is at most 32 KiB", null))));
        assertEquals("`.codespire.d/huge.md` was not read: a rule file is at most 32 KiB.", remembered());

        fx.worker.finish(finish(ReviewRunBinding.Kind.REVIEW, answer("", "")));

        assertEquals(List.of("`.codespire.d/huge.md` was not read: a rule file is at most 32 KiB."),
                fx.last(HarnessReviewGenerated.class).result().ruleNotes());
    }

    @Test
    void aRoundPreparedWithoutNotesFinishesWithoutThem() {
        fx.worker.finish(finish(ReviewRunBinding.Kind.REVIEW, answer("", "")));

        assertTrue(fx.last(HarnessReviewGenerated.class).result().ruleNotes().isEmpty());
    }

    private static String rule(String severity, String category, String rule) {
        return "{\"path\":\"src/A.java\",\"line\":3,\"endLine\":3,\"severity\":\"" + severity + "\",\"category\":\""
                + category + "\",\"message\":\"TEST\",\"scenario\":\"TEST scenario\",\"suggestion\":null,\"rule\":"
                + (rule == null ? "null"
                : "\"" + rule + "\"") + "}";
    }

    /** The prepare remembers which sent files block; the finish caps rule findings with them (4b). */
    @Test
    void theFinishCapsRuleFindingsByTheBlockingFilesThePrepareSent() throws Exception {
        fx.worker.prepare(prepareReview(fx.contextRef(new ContextItem(ContextItem.RULE, ".codespire.d/secrets.md",
                "---\nblocking: true\n---\n- TEST-RULE never log a token", null))));
        assertEquals(".codespire.d/secrets.md",
                fx.idempotency.postedFor(REVIEW_ID, COMMIT).get(HarnessRules.blockingKey(ROUND)));

        fx.worker.finish(finish(ReviewRunBinding.Kind.REVIEW, answer(rule("BLOCKER", "RULES", ".codespire.d/secrets.md")
                + "," + rule("BLOCKER", "RULES", null) + "," + rule("BLOCKER", "SECURITY", null), "")));

        assertEquals(List.of(Severity.MAJOR, Severity.MINOR, Severity.BLOCKER), fx.last(HarnessReviewGenerated.class)
                .result().findings().stream().map(Finding::severity).toList());
    }

    private static String tagged(String severity, String agent) {
        String finding = rule(severity, "CORRECTNESS", null);
        return finding.substring(0, finding.length() - 1) + ",\"agent\":" + (agent == null ? "null" : "\"" + agent + "\"")
                + "}";
    }

    /**
     * A repository agent is its own input; the prepare remembers it, and the finish caps its findings, failing closed
     * on a missing or unknown tag (review agents, spec §1).
     */
    @Test
    void theFinishCapsRepositoryAgentFindings() throws Exception {
        fx.worker.prepare(prepareReview(fx.contextRef(new ContextItem(ContextItem.AGENT, ".codespire.d/db.md",
                "---\nkind: agent\nname: db\nblocking: true\n---\nTEST-AGENT check the migrations.", null))));
        HarnessReviewInputs inputs = fx.last(HarnessReviewPrepared.class).inputs();
        assertEquals(List.of("agents-db.md"), inputs.agentFiles());
        assertTrue(text(inputs, "agents-db.md").contains("TEST-AGENT check the migrations."));
        assertFalse(text(inputs, HarnessReviewInputs.CONTEXT).contains("TEST-AGENT"), "an agent is not context");
        assertEquals("db:true", fx.idempotency.postedFor(REVIEW_ID, COMMIT).get(HarnessRules.agentsKey(ROUND)));

        fx.worker.finish(finish(ReviewRunBinding.Kind.REVIEW, answer(tagged("BLOCKER", "db") + ","
                + tagged("BLOCKER", null) + "," + tagged("BLOCKER", "security"), "")));

        assertEquals(List.of(Severity.MAJOR, Severity.MINOR, Severity.BLOCKER), fx.last(HarnessReviewGenerated.class)
                .result().findings().stream().map(Finding::severity).toList());
    }

    /** The Economy residual on the harness path: any built-in tag passes the agent cap (operator decision 2026-12-05). */
    @Test
    void everyBuiltInTagPassesTheAgentCapOnTheHarnessPath() throws Exception {
        fx.worker.prepare(prepareReview(fx.contextRef(new ContextItem(ContextItem.AGENT, ".codespire.d/db.md",
                "---\nkind: agent\nname: db\n---\nTEST-AGENT check the migrations.", null))));

        fx.worker.finish(finish(ReviewRunBinding.Kind.REVIEW, answer(tagged("BLOCKER", "security") + ","
                + tagged("BLOCKER", "correctness") + "," + tagged("BLOCKER", "rules") + ","
                + tagged("BLOCKER", "tests"), "")));

        assertEquals(List.of(Severity.BLOCKER, Severity.BLOCKER, Severity.BLOCKER, Severity.BLOCKER),
                fx.last(HarnessReviewGenerated.class).result().findings().stream().map(Finding::severity).toList());
    }

    /** A comma tag from the agent fails closed on the harness path (review of PR #501, security/H-1). */
    @Test
    void aCommaTagFailsClosedOnTheHarnessPath() throws Exception {
        fx.worker.prepare(prepareReview(fx.contextRef(new ContextItem(ContextItem.AGENT, ".codespire.d/db.md",
                "---\nkind: agent\nname: db\nblocking: true\n---\nTEST-AGENT check the migrations.", null))));

        fx.worker.finish(finish(ReviewRunBinding.Kind.REVIEW, answer(tagged("BLOCKER", "security,ok-agent") + ","
                + tagged("BLOCKER", "unknown,db"), "")));

        assertEquals(List.of(Severity.MINOR, Severity.MINOR),
                fx.last(HarnessReviewGenerated.class).result().findings().stream().map(Finding::severity).toList());
    }

    /** With no repository agent sent, an untagged finding keeps its severity, as before agents existed. */
    @Test
    void aRoundWithNoAgentsCapsNothingAsAnAgents() {
        fx.worker.finish(finish(ReviewRunBinding.Kind.REVIEW, answer(tagged("BLOCKER", null), "")));

        assertEquals(Severity.BLOCKER, fx.last(HarnessReviewGenerated.class).result().findings().getFirst().severity());
    }

    /** The prepare remembers the inputs it could not read; the finish names them on the result (6a). */
    @Test
    void theFinishNamesTheInputsThePrepareCouldNotRead() throws Exception {
        fx.worker.prepare(prepareReview(fx.contextRef(new ContextItem(ContextItem.INPUT_NOT_READ, "CI checks",
                "The CI checks were not read: TEST reason.", null))));
        assertEquals("The CI checks were not read: TEST reason.",
                fx.idempotency.postedFor(REVIEW_ID, COMMIT).get(HarnessRules.inputsKey(ROUND)));

        fx.worker.finish(finish(ReviewRunBinding.Kind.REVIEW, answer("", "")));

        assertEquals(List.of("The CI checks were not read: TEST reason."),
                fx.last(HarnessReviewGenerated.class).result().inputNotes());
        assertTrue(fx.last(HarnessReviewGenerated.class).result().ruleNotes().isEmpty());
    }

    /** A round an older worker prepared names no blocking file, so a rule finding is capped as non-blocking. */
    @Test
    void aRoundWithNoRememberedBlockingFilesCapsToMinor() {
        fx.worker.finish(finish(ReviewRunBinding.Kind.REVIEW, answer(rule("MAJOR", "RULES", ".codespire.d/x.md"), "")));

        assertEquals(Severity.MINOR, fx.last(HarnessReviewGenerated.class).result().findings().getFirst().severity());
    }

    /** The harness finish leaves out a finding with no failure scenario too, and counts it (7a). */
    @Test
    void theFinishLeavesOutAFindingWithNoFailureScenario() {
        String unproven = "{\"path\":\"src/A.java\",\"line\":3,\"endLine\":3,\"severity\":\"MAJOR\","
                + "\"category\":\"CORRECTNESS\",\"message\":\"TEST-UNPROVEN\",\"suggestion\":null}";

        fx.worker.finish(finish(ReviewRunBinding.Kind.REVIEW, answer(rule("MINOR", "CORRECTNESS", null) + "," + unproven,
                "")));

        ReviewResult result = fx.last(HarnessReviewGenerated.class).result();
        assertEquals(List.of("TEST"), result.findings().stream().map(Finding::message).toList());
        assertEquals(1, result.unprovenDropped());
    }

    /** The agent's own count of the findings its self-check removed reaches the result (7b). */
    @Test
    void theFinishCarriesTheSelfCheckCount() {
        String answer = answer(rule("MINOR", "CORRECTNESS", null), "");
        String counted = answer.substring(0, answer.length() - 1) + ",\"verifyDropped\":2}";

        fx.worker.finish(finish(ReviewRunBinding.Kind.REVIEW, counted));

        ReviewResult result = fx.last(HarnessReviewGenerated.class).result();
        assertEquals(2, result.verifyDropped());
        assertEquals(List.of("TEST"), result.findings().stream().map(Finding::message).toList());
    }

    /** An answer that gives no count reads as nothing removed. */
    @Test
    void aFinishWithNoSelfCheckCountRemovedNothing() {
        fx.worker.finish(finish(ReviewRunBinding.Kind.REVIEW, answer(rule("MINOR", "CORRECTNESS", null), "")));

        assertEquals(0, fx.last(HarnessReviewGenerated.class).result().verifyDropped());
    }

    private static String text(HarnessReviewInputs inputs, String name) {
        return inputs.files().stream().filter(f -> f.name().equals(name)).map(HarnessReviewInputs.InputFile::text)
                .findFirst().orElse(null);
    }
}
