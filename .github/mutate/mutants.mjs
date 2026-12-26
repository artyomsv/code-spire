export const G={
 "one": [
  {
   "id": "762.r1.1-claim-has-the-whole-life-after-a-fault",
   "tests": ":spire-run-worker:test --rerun --tests *.PermitTooLateTest --tests *.PermitTriesTest",
   "expect": [
    "PermitTooLateTest.aSecondTryThatIsSlowItselfClaimsNothing"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PermitTries.java",
     "return hasLostTime ? lateFrom : request.permit().expiresAt();",
     "return request.permit().expiresAt();"
    ]
   ]
  }
 ]
};
