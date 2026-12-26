export const G={
 "one": [
  {
   "id": "r2.25-time-is-looked-at-before-the-read",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTooLateTest --tests *.PermitOwnClaimTest --tests *.PermitTriesTest --tests *.PermitTurnsTest --tests *.PermitDuringTheStopTest",
   "expect": [
    "PermitTooLateTest.aClaimWhoseRowIsReadTooLateGoesBack"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkRunWorker.java",
     "            WorkRunStore.Held run=store.find(request.runId()).orElseThrow(()->new IllegalStateException(\"The claimed run \"+request.runId()+\" has no row\"));\n            if(handBacks.endsAfterTheClaim(tries))return false; // Last: the claim and the read may have taken long, and a link to the build can take the time of the stop.\n",
     "            if(handBacks.endsAfterTheClaim(tries))return false; // Last: the claim and the read may have taken long, and a link to the build can take the time of the stop.\n            WorkRunStore.Held run=store.find(request.runId()).orElseThrow(()->new IllegalStateException(\"The claimed run \"+request.runId()+\" has no row\"));\n"
    ]
   ]
  },
  {
   "id": "r2.13-late-claim-does-not-end",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTooLateTest --tests *.PermitOwnClaimTest --tests *.PermitTriesTest --tests *.PermitTurnsTest --tests *.PermitDuringTheStopTest",
   "expect": [
    "PermitTooLateTest.aClaimWhoseAnswerCameTooLateGoesBack",
    "PermitTooLateTest.aLateClaimThatCannotGoBackGivesItsLeaseBack"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkRunWorker.java",
     "if(handBacks.endsAfterTheClaim(tries))return false;",
     "if(handBacks.gaveBack(tries) && registry.isStopping())return false;"
    ]
   ]
  },
  {
   "id": "r2.15-publisher-after-a-takeover",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTooLateTest --tests *.PermitOwnClaimTest --tests *.PermitTriesTest --tests *.PermitTurnsTest --tests *.PermitDuringTheStopTest",
   "expect": [
    "PermitTooLateTest.aLateClaimThatAnotherWorkerTookOverIsLeftAlone"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitHandBack.java",
     "if (tries.mayClaim()) {",
     "if (true) {"
    ]
   ]
  },
  {
   "id": "r2.18-late-claim-with-a-lost-answer-is-only-let-go",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTooLateTest --tests *.PermitOwnClaimTest --tests *.PermitTriesTest --tests *.PermitTurnsTest --tests *.PermitDuringTheStopTest",
   "expect": [
    "PermitTooLateTest.aLateClaimWhoseAnswerWasLostGoesBack"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkRunWorker.java",
     "{tries.failed();handBacks.givesUp(tries);}",
     "handBacks.letGo(request.runId());"
    ]
   ]
  },
  {
   "id": "r2.19-lost-answer-is-no-fault",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTooLateTest --tests *.PermitOwnClaimTest --tests *.PermitTriesTest --tests *.PermitTurnsTest --tests *.PermitDuringTheStopTest",
   "expect": [
    "PermitTooLateTest.aLateClaimWhoseAnswerWasLostGoesBack"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkRunWorker.java",
     "{tries.failed();handBacks.givesUp(tries);}",
     "handBacks.givesUp(tries);"
    ]
   ]
  }
 ]
};
