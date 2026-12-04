# Review quality, increment 4b (rule severity cap and code-spire's rule files), Implementation Plan

> REQUIRED SUB-SKILL: superpowers:executing-plans (native, as for 4a).

**Spec:** docs/superpowers/specs/2026-12-03-review-quality-design.md §2, "Severity of rule findings" and "The rule
category is enforced in code". Global constraints as in docs/superpowers/plans/2026-12-04-review-quality-4a-rule-files.md.

## Rulings

1. **The cap runs inside `ReviewClipping.apply` on the API path,** right after the rule notes. `ReviewWorker` is over
   its size limit and must not grow; `ReviewClipping` already applies what the prompt build implies for the parsed
   result. Cost if wrong: one move later.
2. **"Delivered" means sent.** The API path takes the blocking names from the files `RuleSelection` sent; the harness
   from the files written to `/inputs`. A blocking file cut for the budget cannot raise a finding to MAJOR.
3. **The harness persists the blocking names under `harness:blocking#<round>`;** a missing key (an older worker's
   round) caps as non-blocking, so the cap fails closed.
4. **code-spire's rule files are adapted, not copied:** the Spring, MDC, Feign and JHipster parts of the operator's
   rules do not apply to this Quarkus codebase, and "never swallow an exception" is narrowed to allow the documented
   best-effort steps `.codespire` already describes. Headers use the flow-list form the parser reads.
5. **The posted comment does not show the cited rule file yet:** `ReviewWorker` must not grow.

## Tasks

1. `Finding.rule` (7th component, withers `withSeverity`/`withRule`, older constructors kept), `FindingsParser`
   reads `rule`, the locked contract and the rules lens ask for it; schema snapshot gates `Finding`.
2. `RuleSeverityCap.apply(ReviewResult, Set<String> blocking)`; `RuleSelection.blockingAmong`; `ReviewPromptBuilder.Rules`
   (notes, blocking) on `Built`; the cap in `ReviewClipping.apply`; `HarnessRules.remember/applied` and the
   `harness:blocking#<round>` claim.
3. `.codespire.d/`: clean-code-general, clean-code-java, observability-and-logging, secrets-and-env-handling (blocking);
   `OwnRuleFilesTest`.
4. Docs: REPO-RULES (enforced in code), HISTORY, UNVERIFIED.

## Mutation checks (in CI, after green)

The RULES-category cap; the cited-file cap; the blocking exception; the never-raise guard; the API call site; the
harness call site and the persisted blocking names; `blockingAmong`'s sent-only and malformed checks; the parser's
blank/"null" rule.
