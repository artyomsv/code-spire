export const G={
 "new": [
  {
   "id": "766.28-another-arm-always-gives-a-number",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereFaultTest --tests *.HeldElsewhereTest --tests *.HeldPlacesTest --tests *.StoredBuildsTest",
   "expect": [
    "HeldElsewhereTest.anotherArmGivesNoNumberOnceTheDiskIsDropped"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "Long order = row.isDropped() && !host.arm().equals(row.arm()) ? null : (Long) row.order();",
     "Long order = row.order();"
    ]
   ]
  },
  {
   "id": "766.29-another-arm-never-gives-a-number",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereFaultTest --tests *.HeldElsewhereTest --tests *.HeldPlacesTest --tests *.StoredBuildsTest",
   "expect": [
    "HeldElsewhereTest.anotherArmGivesNoNumberOnceTheDiskIsDropped"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "row.isDropped() && !host.arm()",
     "!host.arm()"
    ]
   ]
  },
  {
   "id": "766.30-fault-of-the-store-row-leaves-the-consumer",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereFaultTest --tests *.HeldElsewhereTest --tests *.HeldPlacesTest --tests *.StoredBuildsTest",
   "expect": [
    "HeldElsewhereFaultTest.aBuildInAStoreIsNotGivenBackForAFaultOfTheDatabase"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "        try {\n            return stored.isSaidWhole(need.runId(), need.store(), need.heldRunId());\n        } catch (IllegalStateException failure) {\n            throw new Unread(failure);\n        }\n",
     "        return stored.isSaidWhole(need.runId(), need.store(), need.heldRunId());\n"
    ]
   ]
  },
  {
   "id": "766.31-unread-is-a-silent-store",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereFaultTest --tests *.HeldElsewhereTest --tests *.HeldPlacesTest --tests *.StoredBuildsTest",
   "expect": [
    "HeldElsewhereFaultTest.aBuildInAStoreIsNotGivenBackForAFaultOfTheDatabase",
    "StoredBuildsTest.aFailedDatabaseIsNoSilentStore"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/StoredBuilds.java",
     "        } catch (BuildStores.Unread failure) {\n            throw failure;\n",
     ""
    ]
   ]
  },
  {
   "id": "766.32-store-that-was-not-kept-is-kept",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereFaultTest --tests *.HeldElsewhereTest --tests *.HeldPlacesTest --tests *.StoredBuildsTest",
   "expect": [
    "HeldElsewhereFaultTest.aBuildInAStoreIsNotGivenBackForAFaultOfTheDatabase"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/BuildStores.java",
     "return !(unusable instanceof SQLException);",
     "return true;"
    ]
   ]
  },
  {
   "id": "766.33-unread-leaves-is-whole",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereFaultTest --tests *.HeldElsewhereTest --tests *.HeldPlacesTest --tests *.StoredBuildsTest",
   "expect": [
    "StoredBuildsTest.aFailedDatabaseIsNoSilentStore"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/StoredBuilds.java",
     "        try {\n            return isAnsweredWhole(runId);\n        } catch (BuildStores.Unread failure) {\n            LOG.warnf(WithoutText.of(failure), \"run %s: the database did not say how to reach its build store\", runId);\n            return false;\n        }\n",
     "        return isAnsweredWhole(runId);\n"
    ]
   ]
  },
  {
   "id": "766.24a-answer-has-no-order",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereFaultTest --tests *.HeldElsewhereTest --tests *.HeldPlacesTest --tests *.StoredBuildsTest",
   "expect": [
    "HeldPlacesTest.eachLaterLookHasAHigherNumber"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "need.dispatchedAt(), order)",
     "need.dispatchedAt(), null)"
    ]
   ]
  }
 ],
 "old": [
  {
   "id": "4.8-dropped-is-asked",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereFaultTest --tests *.HeldElsewhereTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "isReadFromAnyHost && row.isDropped() || ",
     ""
    ]
   ],
   "expect": [
    "afterTheDropAMissingObjectIsALostBuild"
   ]
  },
  {
   "id": "4.9-gone-object-is-whole",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereFaultTest --tests *.HeldElsewhereTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "return stored.isSaidWhole(need.runId(), need.store(), need.heldRunId());",
     "return true;"
    ]
   ],
   "expect": [
    "aBuildWhoseObjectIsGoneGoesToTheHostThatHasItsDisk"
   ]
  },
  {
   "id": "4.10-stored-is-never-read",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereFaultTest --tests *.HeldElsewhereTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "return stored.isSaidWhole(need.runId(), need.store(), need.heldRunId());",
     "return false;"
    ]
   ],
   "expect": [
    "aStoredDockerBuildIsTakenByAnyDockerHost"
   ]
  },
  {
   "id": "4.11-store-is-not-learned",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereFaultTest --tests *.HeldElsewhereTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "need.runId(), need.store(), need.heldRunId()",
     "need.runId(), null, need.heldRunId()"
    ]
   ],
   "expect": [
    "theStoreOfTheCommandIsLearnedBeforeItIsAsked"
   ]
  },
  {
   "id": "4.11b-real-reader-learns-nothing",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereFaultTest --tests *.HeldElsewhereTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/StoredBuilds.java",
     "if (!learn(commandRunId, store)) {",
     "if (false) {"
    ]
   ],
   "expect": [
    "HeldElsewhereFaultTest.aBuildInAStoreIsNotGivenBackForAFaultOfTheDatabase"
   ]
  },
  {
   "id": "4.12-any-arm-reads-the-store",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereFaultTest --tests *.HeldElsewhereTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     " && host.armOfDropped() != null",
     ""
    ]
   ],
   "expect": [
    "anotherArmAndAnotherNamespaceGiveItBack"
   ]
  },
  {
   "id": "4.13-arm-is-not-asked",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereFaultTest --tests *.HeldElsewhereTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     "        if (!host.arm().equals(row.arm())) {\n            return false;\n        }\n",
     ""
    ]
   ],
   "expect": [
    "anotherArmAndAnotherNamespaceGiveItBack"
   ]
  },
  {
   "id": "4.28-disk-is-not-asked",
   "tests": ":spire-run-worker:test --rerun --tests *.HeldElsewhereFaultTest --tests *.HeldElsewhereTest --tests *.RenamedHostTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldElsewhere.java",
     " || isOnThisDisk(need.heldRunId(), row)",
     ""
    ]
   ],
   "expect": [
    "aBuildOfTheOldNameIsStillPublished",
    "aBuildOfTheOldNameIsStillCheckedAndContinued"
   ]
  }
 ]
};
