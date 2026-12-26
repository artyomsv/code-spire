export const G={
 "send-1": [
  {
   "id": "766.34-joined-run-is-compared",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkSendRaceIT --tests *.WorkMisplacedLateIT",
   "expect": [
    "WorkSendRaceIT.theAnswerToTheFirstSendDoesNotSettleTheClaimItWaitedFor"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkRunDispatcher.java",
     "\"UPDATE work_run_effect SET state=?,reason=? WHERE attempt_id=? AND state='uncertain' AND dispatched_at=?\"",
     "\"UPDATE work_run_effect e SET state=?,reason=? FROM factory_run r WHERE e.attempt_id=? AND e.state='uncertain' AND r.run_id=e.run_id AND r.started_at=?\""
    ]
   ]
  },
  {
   "id": "766.35-any-send-is-settled",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkSendRaceIT --tests *.WorkMisplacedLateIT",
   "expect": [
    "WorkSendRaceIT.theAnswerToTheFirstSendDoesNotSettleTheClaimItWaitedFor",
    "WorkMisplacedLateIT.theAnswerToTheFirstSendDoesNotSettleTheClaimOfTheSecond"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkRunDispatcher.java",
     " AND state='uncertain' AND dispatched_at=?\"",
     " AND state='uncertain' AND (dispatched_at=? OR TRUE)\""
    ]
   ]
  },
  {
   "id": "766.36-claim-writes-no-send",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkSendRaceIT --tests *.WorkMisplacedLateIT",
   "expect": [
    "WorkMisplacedLateIT.aSecondAnswerDoesNotTouchABuildThatWasSentAgain"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkRunDispatcher.java",
     "required_start_head=?,dispatched_at=? WHERE",
     "required_start_head=? WHERE"
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkRunDispatcher.java",
     "            ps.setTimestamp(5,Timestamp.from(command.dispatchedAt()));ps.setObject(6,attempt);",
     "            ps.setObject(5,attempt);"
    ]
   ]
  }
 ],
 "send-2": [
  {
   "id": "766.37-sweep-takes-any-send",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkSendRaceIT --tests *.WorkMisplacedLateIT",
   "expect": [
    "WorkSendRaceIT.theSweepDoesNotTakeBackTheClaimItWaitedFor"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactoryQueueRows.java",
     " + \" AND (e.dispatched_at IS NULL OR e.dispatched_at=r.started_at)\"",
     ""
    ]
   ]
  },
  {
   "id": "766.38-send-stays-in-the-row",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkSendRaceIT --tests *.WorkMisplacedLateIT",
   "expect": [
    "WorkMisplacedLateIT.aBuildThatCameBackIsAtNoSend"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkMisplaced.java",
     "\", dispatched_at = NULL WHERE attempt_id",
     "\" WHERE attempt_id"
    ]
   ]
  },
  {
   "id": "766.4-command-has-no-moment",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkSendRaceIT --tests *.WorkMisplacedLateIT",
   "expect": [
    "WorkMisplacedLateIT.aSecondAnswerDoesNotTouchABuildThatWasSentAgain"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkRunDispatcher.java",
     "return new Claimed(command,target);",
     "return new Claimed(command.sentAt(null),target);"
    ]
   ]
  },
  {
   "id": "766.6-any-claim-is-settled",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkSendRaceIT --tests *.WorkMisplacedLateIT",
   "expect": [
    "WorkMisplacedLateIT.theAnswerToTheFirstSendDoesNotSettleTheClaimOfTheSecond"
   ],
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkRunDispatcher.java",
     " AND state='uncertain' AND dispatched_at=?\"",
     " AND state='uncertain'\""
    ],
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkRunDispatcher.java",
     "ps.setTimestamp(4,Timestamp.from(claimed.command().dispatchedAt()));",
     ""
    ]
   ]
  }
 ],
 "older": [
  {
   "id": "3.25-claim-does-not-ask-the-host",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkStepHostIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/WorkRunDispatcher.java",
     "claim.turn().at(starts.placeOf(c,history))",
     "claim.turn()"
    ]
   ],
   "expect": [
    "theClaimAsksForTheHostItself"
   ]
  },
  {
   "id": "5.42-never-ran-keeps-its-wait",
   "tests": ":spire-orchestrator:test --rerun --tests *.WorkHostWaitIT",
   "edits": [
    [
     "spire-orchestrator/src/main/java/dev/codespire/orchestrator/work/FactoryQueueRows.java",
     "'dispatch_resolved_never_ran',\"\n            + \"waits_for_host_since=NULL,given_back_at=NULL\" + NEVER_RAN",
     "'dispatch_resolved_never_ran'\" + NEVER_RAN"
    ]
   ],
   "expect": [
    "aBuildThatNeverRanStartsANewWait"
   ]
  }
 ]
};
