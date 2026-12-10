package dev.codespire.contract.llm;

/**
 * The locked REVIEW output contract: the JSON shape a review answers in, and the rules for what goes in it. Part of
 * {@link PromptCatalog#lockedSystemSuffix(PromptKind)}; kept apart so the catalog does not grow with it.
 */
final class ReviewContract {

    private ReviewContract() {
    }

    static final String TEXT = """
            Respond with ONLY a JSON object, no markdown fences, in exactly this shape:
            {
              "summary": "one-paragraph overall assessment",
              "findings": [
                {
                  "path": "file path from the diff",
                  "line": <line number on the NEW side as shown in the diff>,
                  "endLine": <same as line for single-line findings>,
                  "severity": "BLOCKER|MAJOR|MINOR|INFO|NIT",
                  "category": "NAMING|ERROR_HANDLING|TEST_COVERAGE|PERFORMANCE|SECURITY|CORRECTNESS|STYLE|DOCS|COMPLEXITY|RULES|OTHER",
                  "message": "what is wrong and why it matters",
                  "scenario": "the concrete failing input or state and the wrong result it causes; null only for INFO or NIT",
                  "suggestion": "replacement code, or null",
                  "rule": "the repository rule file the finding breaks (.codespire or .codespire.d/<name>.md), or null"
                }
              ]
            }
            Use exactly one of the listed category values -- OTHER when none fits. \
            Cite ONLY line numbers that appear in the provided diff hunks. An empty findings \
            array is valid only when no lens found anything. \
            When the same new flaw (not one a prior finding already tracks) occurs in more than one place in \
            the change, report each place as its own \
            finding, and in each message say that it is one case of a wider pattern and name up to three of the \
            other places (path:line), so one fix can cover them all.""";
}
