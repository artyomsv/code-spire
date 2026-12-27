export const G={
 "row-45": [
  {
   "id": "763.45-time-does-not-begin",
   "tests": ":spire-runtime-k8s:test --rerun --tests *.MoveWithASlowRemovalTest",
   "expect": [
    "MoveWithASlowRemovalTest.theTimeOfTheAgentBeginsBeforeTheRemoval"
   ],
   "edits": [
    [
     "spire-runtime-k8s/src/main/java/dev/codespire/runtime/k8s/PairStart.java",
     "            attempt.time().begin(end);\n",
     ""
    ]
   ]
  }
 ]
};
