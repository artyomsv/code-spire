export const G={
 "orchestrator": [
  {
   "id": "774.asked-for",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkResumeBuildIT --tests *.WorkResumeVerifyIT --tests *.WorkUnverifiedLandIT",
   "edits": []
  },
  {
   "id": "774.also-changed",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkResumeStepsIT --tests *.WorkResumeMatrixIT --tests *.WorkReviewIT",
   "edits": []
  },
  {
   "id": "774.45b-missing-login-is-accepted",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkReviewerRequestIT",
   "expect": [
    "WorkReviewerRequestIT.aReviewerThatTheForgeDidNotAddIsShownAndAskedAgain"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubReviewerRequest.java",
     "if (!lists(requested, login)) throw",
     "if (false) throw"
    ]
   ],
   "param": []
  }
 ],
 "quick": [
  {
   "id": "774.github",
   "tests": ":spire-scm-github:test --rerun",
   "edits": []
  },
  {
   "id": "774.types",
   "tests": "set -o pipefail; cd spire-ui && npx tsc --noEmit 2>&1 | sed 's/^/FAIL /' && echo PASS tsc",
   "edits": []
  },
  {
   "id": "774.screens",
   "tests": "set -o pipefail; cd spire-ui && NO_COLOR=1 npx vitest run src/components/work-items --reporter=verbose 2>&1 | sed -E 's/^ *✓/PASS/; s/^ *×/FAIL/'",
   "edits": []
  },
  {
   "id": "774.45a-missing-login-is-accepted",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubReviewerRequestTest",
   "expect": [
    "GitHubReviewerRequestTest.aLoginThatIsNotListedWasRefused",
    "GitHubReviewerRequestTest.oneMissingLoginOfSeveralIsARefusal"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubReviewerRequest.java",
     "if (!lists(requested, login)) throw",
     "if (false) throw"
    ]
   ],
   "param": []
  },
  {
   "id": "774.46-case-of-the-login-counts",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubReviewerRequestTest",
   "expect": [
    "GitHubReviewerRequestTest.aLoginInAnotherCaseIsTheSameLogin"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubReviewerRequest.java",
     "login.equalsIgnoreCase(",
     "login.equals("
    ]
   ],
   "param": []
  },
  {
   "id": "774.47-no-list-is-no-fault",
   "tests": ":spire-scm-github:test --rerun --tests *.GitHubReviewerRequestTest",
   "expect": [
    "GitHubReviewerRequestTest.anAnswerWithoutAListIsAFaultAndNoRefusal"
   ],
   "edits": [
    [
     "spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubReviewerRequest.java",
     "if (!requested.isArray()) {",
     "if (false) {"
    ]
   ],
   "param": [
    "GitHubReviewerRequestTest.anAnswerWithoutAListIsAFaultAndNoRefusal"
   ]
  },
  {
   "id": "774.48-no-words-for-the-refusal",
   "tests": "set -o pipefail; cd spire-ui && NO_COLOR=1 npx vitest run src/components/work-items/landProofReasons.test.ts --reporter=verbose 2>&1 | sed -E 's/^ *✓/PASS/; s/^ *×/FAIL/'",
   "expect": [
    "says that the reviewer is asked again: reviewer_not_added"
   ],
   "edits": [
    [
     "spire-ui/src/components/work-items/workReasons.ts",
     "  reviewer_not_added: 'The forge took the request but did not add the reviewer. The user name of the reviewer account is unknown there, or it cannot review in this repository. Check the name in Settings → Accounts and its access. After a new name on the forge, enter the token of the account again. The factory asks again after 10 minutes. ' + REQUEST_IS_NO_START,\n",
     ""
    ]
   ],
   "param": []
  }
 ]
};
