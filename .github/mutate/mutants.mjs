export const G={
 "fresh1": [
  {
   "id": "764.1-row-without-a-host-is-here",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "TwoHostsRowsTest.nobodyRecordsABuildWithoutAHostAsGone",
    "TwoHostsRowsTest.aBuildWithoutAHostIsAbandonedAfterTwoHoursAndNotAtOnce"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "IS_HERE = \"held_on=?\"",
     "IS_HERE = \"(held_on=? OR held_on IS NULL)\""
    ]
   ]
  },
  {
   "id": "764.2-started-host-is-not-known",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "KnownHostsTest.aHostThatHasOnlyStartedIsKnownAndGetsItsBuildsLater"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/KnownHosts.java",
     "NOT EXISTS (SELECT 1 FROM runworker.run_host h WHERE h.arm=? AND h.host<>?)",
     "(true OR NOT EXISTS (SELECT 1 FROM runworker.run_host h WHERE h.arm=? AND h.host<>?))"
    ]
   ]
  },
  {
   "id": "764.3-start-records-no-host",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "KnownHostsTest.aHostThatHasOnlyStartedIsKnownAndGetsItsBuildsLater"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "        KnownHosts.add(dataSource, host);\n",
     ""
    ]
   ]
  },
  {
   "id": "764.4-host-of-every-arm-counts",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "KnownHostsTest.aHostOfAnotherArmThatHasStartedChangesNothing"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/KnownHosts.java",
     "WHERE h.arm=? AND h.host<>?",
     "WHERE (true OR h.arm=?) AND h.host<>?"
    ]
   ]
  },
  {
   "id": "764.5-second-start-fails",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "KnownHostsTest.aHostOfAnotherArmThatHasStartedChangesNothing"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/KnownHosts.java",
     " ON CONFLICT DO NOTHING",
     ""
    ]
   ]
  },
  {
   "id": "764.6-no-name-for-all",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "KnownHostsTest.oneHostReleasesAnOldBuildWhoseUnitIsGone"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "(host.takesBuilds() ? nameAll() : 0)",
     "0"
    ]
   ]
  },
  {
   "id": "764.7-start-does-not-warn",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "KnownHostsTest.theStartSaysThatOldBuildsNeedAHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "        KnownHosts.warnAboutRowsWithoutAHost(dataSource, host);\n",
     ""
    ]
   ]
  },
  {
   "id": "764.8-warns-with-the-lane-off",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "KnownHostsTest.theStartSaysThatOldBuildsNeedAHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/KnownHosts.java",
     "if (!host.takesBuilds()) {",
     "if (false) {"
    ]
   ]
  },
  {
   "id": "764.9-released-builds-count",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "KnownHostsTest.theStartSaysThatOldBuildsNeedAHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/KnownHosts.java",
     " AND released_at IS NULL",
     ""
    ]
   ]
  },
  {
   "id": "764.10-question-has-no-limit",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "HeldHostsSilentRuntimeTest.theStartGoesOnAndHoldsNoConnectionMeanwhile"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "question.ask(() -> listedHere(unnamed), listLimit)",
     "listedHere(unnamed)"
    ]
   ]
  },
  {
   "id": "764.11-connection-is-held-meanwhile",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "HeldHostsSilentRuntimeTest.theStartGoesOnAndHoldsNoConnectionMeanwhile"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "    private int nameListed() throws SQLException {\n",
     "    private int nameListed() throws SQLException {\n        try (Connection held = dataSource.getConnection()) {\n"
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "            named += name(row.runId());\n        }\n        return named;\n",
     "            named += name(row.runId());\n        }\n        return named;\n        }\n"
    ]
   ]
  },
  {
   "id": "764.12-second-question-while-the-first-is-open",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "HeldHostsSilentRuntimeTest.theQuestionEndsAndTheNextOneWaitsForNoAnswerButAsksAgainAfterIt"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/RuntimeQuestion.java",
     "if (asking != null && asking.isAlive()) {",
     "if (false) {"
    ]
   ]
  }
 ],
 "fresh2": [
  {
   "id": "764.13-refused-name-is-repeated",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "RunHostTest.refusesANameWithOtherSignsAndDoesNotRepeatIt"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/RunHost.java",
     "\"The name of this host cannot be used. Set \"",
     "\"The name of this host is \" + name + \". Set \""
    ]
   ]
  },
  {
   "id": "764.14-text-of-a-refusal-is-logged",
   "tests": ":spire-runtime-docker:test --rerun --tests *.DaemonIdTest --tests *.DaemonIdIT",
   "expect": [
    "DaemonIdTest.theTextOfARefusalIsNotLogged"
   ],
   "edits": [
    [
     "spire-runtime-docker/src/main/java/dev/codespire/runtime/docker/DaemonId.java",
     "WithoutText.of(refused.getCause())",
     "refused.getCause()"
    ]
   ]
  },
  {
   "id": "764.15-text-of-a-failed-removal-is-logged",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "TwoHostsRowsTest.aRemovalThatFailsIsLoggedWithItsStackAndWithoutItsText"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldRemovals.java",
     "LOG.warnf(WithoutText.of(failure), \"run %s: published workspace cleanup deferred\", id);",
     "LOG.warnf(failure, \"run %s: published workspace cleanup deferred\", id);"
    ]
   ]
  },
  {
   "id": "764.16-failed-removal-has-no-stack",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "TwoHostsRowsTest.aRemovalThatFailsIsLoggedWithItsStackAndWithoutItsText"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldRemovals.java",
     "LOG.warnf(WithoutText.of(failure), \"run %s: published workspace cleanup deferred\", id);",
     "LOG.warnf(\"run %s: published workspace cleanup deferred (%s)\", id, failure.getClass().getSimpleName());"
    ]
   ]
  },
  {
   "id": "762.r1.1-claim-has-the-whole-life-after-a-fault",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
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
  },
  {
   "id": "764.19-removal-names-nothing",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "UnnamedBuildTest.aRetiredBuildGetsItsHostAndIsRecorded",
    "UnnamedBuildTest.aPublishedBuildGetsItsHostAndIsRecorded"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldRemovals.java",
     "        worker.store.nameBeforeRemoval(new UnnamedBuild(unit, publication));\n",
     ""
    ]
   ]
  },
  {
   "id": "764.20-name-after-the-removal",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "UnnamedBuildTest.aRemovalThatFailsHalfwayIsStillOwedHere"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldRemovals.java",
     "        worker.store.nameBeforeRemoval(new UnnamedBuild(unit, publication));\n        publication.destroyHeld(unit, new PublicationKey(publicationKey));\n",
     "        publication.destroyHeld(unit, new PublicationKey(publicationKey));\n        worker.store.nameBeforeRemoval(new UnnamedBuild(unit, publication));\n"
    ]
   ]
  },
  {
   "id": "764.21-publisher-alone-names-the-build",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "UnnamedBuildTest.aPublisherAloneNamesNoStoredBuild"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnnamedBuild.java",
     "return HeldHosts.isMadeHere(runtime, unit, isStored);",
     "return true;"
    ]
   ]
  },
  {
   "id": "764.22-dropped-disk-is-warned-about",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "KnownHostsTest.theStartSaysNothingAboutABuildWhoseDiskWasDropped"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/KnownHosts.java",
     "(handoff_dropped_at IS NULL OR held_by IS DISTINCT FROM ?)",
     "(true OR held_by IS DISTINCT FROM ?)"
    ]
   ]
  },
  {
   "id": "764.23-namespace-build-is-not-warned-about",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "KnownHostsTest.theStartSaysNothingAboutABuildWhoseDiskWasDropped"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/KnownHosts.java",
     "held_by IS DISTINCT FROM ?",
     "held_by<>?"
    ]
   ]
  },
  {
   "id": "764.24-dropped-build-without-a-host-stays",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "TwoHostsRowsTest.nobodyRecordsABuildWithoutAHostAsGone"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "MAY_BE_RECORDED_GONE = \"(\" + IS_HERE + \" OR (handoff_dropped_at IS NOT NULL AND held_by=?",
     "MAY_BE_RECORDED_GONE = \"(\" + IS_HERE + \" OR (handoff_dropped_at IS NOT NULL AND held_on IS NOT NULL AND held_by=?"
    ]
   ]
  },
  {
   "id": "764.26-nameAll-has-no-sixth-value",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "expect": [
    "KnownHostsTest",
    "HeldHostsTest"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "            ps.setString(6, host.id());\n            return ps.executeUpdate();\n",
     "            return ps.executeUpdate();\n"
    ]
   ]
  }
 ],
 "old": [
  {
   "id": "1.1-due-any-host",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldReleases.java",
     "HeldHosts.MAY_BE_RECORDED_GONE + \" AND \" + NOTHING_STARTS_FROM_IT + \"\"\"",
     "\"(true OR \" + HeldHosts.MAY_BE_RECORDED_GONE + \")\" + \" AND \" + NOTHING_STARTS_FROM_IT + \"\"\""
    ]
   ],
   "expect": [
    "TwoHostsRowsTest.anotherHostIsNeverGivenAFinishedBuild"
   ]
  },
  {
   "id": "1.2-stillDue-any-host",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldReleases.java",
     "HeldHosts.MAY_BE_RECORDED_GONE + \" AND \" + NOTHING_STARTS_FROM_IT)) {",
     "\"(true OR \" + HeldHosts.MAY_BE_RECORDED_GONE + \")\" + \" AND \" + NOTHING_STARTS_FROM_IT)) {"
    ]
   ],
   "expect": [
    "TwoHostsRowsTest.anotherHostIsNeverGivenAFinishedBuild"
   ]
  },
  {
   "id": "1.3-released-any-host",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkRunStore.java",
     "+HeldHosts.MAY_BE_RECORDED_GONE,runId,",
     "+\"(true OR \" + HeldHosts.MAY_BE_RECORDED_GONE + \")\",runId,"
    ]
   ],
   "expect": [
    "TwoHostsRowsTest.anotherHostIsNeverGivenAFinishedBuild"
   ]
  },
  {
   "id": "1.4-awaitingRelease-any-host",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkRunStore.java",
     "WHERE release_pending AND \"+HeldHosts.MAY_BE_RECORDED_GONE+\"",
     "WHERE release_pending AND \"+\"(true OR \" + HeldHosts.MAY_BE_RECORDED_GONE + \")\"+\""
    ]
   ],
   "expect": [
    "TwoHostsRowsTest.anotherHostDoesNotRecordARetiredOrAPublishedBuildAsRemoved"
   ]
  },
  {
   "id": "1.8-disks-owed-any-host",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldDisks.java",
     ".formatted(OWED, HeldHosts.IS_HERE)",
     ".formatted(OWED, \"(true OR \" + HeldHosts.IS_HERE + \")\")"
    ]
   ],
   "expect": [
    "TwoHostsRowsTest.anotherHostNeverRecordsADroppedDisk"
   ]
  },
  {
   "id": "1.9-disks-isOwed-any-host",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldDisks.java",
     "OWED + \" AND \" + HeldHosts.IS_HERE",
     "OWED + \" AND \" + \"(true OR \" + HeldHosts.IS_HERE + \")\""
    ]
   ],
   "expect": [
    "TwoHostsRowsTest.anotherHostNeverRecordsADroppedDisk"
   ]
  },
  {
   "id": "1.10-dropped-disk-never-gone",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "(handoff_dropped_at IS NOT NULL AND held_by=?))\"",
     "(handoff_dropped_at IS NOT NULL AND held_by=? AND false))\""
    ]
   ],
   "expect": [
    "TwoHostsRowsTest.anyDockerHostClosesABuildWhoseDiskIsDropped"
   ]
  },
  {
   "id": "1.12-abandoned-any-host",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "NOBODY_ENDS_IT, HeldHosts.IS_HERE);",
     "NOBODY_ENDS_IT, \"(true OR \" + HeldHosts.IS_HERE + \")\");"
    ]
   ],
   "expect": [
    "TwoHostsRowsTest.aBuildOfAnotherHostIsAbandonedAfterTwoHoursAndNotAtOnce"
   ]
  },
  {
   "id": "1.13-own-host-is-not-here",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "IS_HERE = \"held_on=?\"",
     "IS_HERE = \"(held_on=? AND false)\""
    ]
   ],
   "expect": [
    "TwoHostsRowsTest.twoWorkersOfOneHostStillReplaceEachOther"
   ]
  },
  {
   "id": "1.16-nameAll-beside-another-host",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/KnownHosts.java",
     "NOT EXISTS (SELECT 1 FROM runworker.work_run o WHERE o.held_by=? AND o.held_on<>?)",
     "(true OR NOT EXISTS (SELECT 1 FROM runworker.work_run o WHERE o.held_by=? AND o.held_on<>?))"
    ]
   ],
   "expect": [
    "HeldHostsTest.aSecondHostNamesNothing"
   ]
  },
  {
   "id": "1.17-nameAll-with-lane-off",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "(host.takesBuilds() ? nameAll() : 0)",
     "nameAll()"
    ]
   ],
   "expect": [
    "HeldHostsTest.aHostWithItsLaneOffLeavesARowWithoutAHost",
    "aHostWithItsLaneOffNamesOnlyWhatItHas"
   ]
  },
  {
   "id": "1.18-no-nameListed",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     " + nameListed()",
     ""
    ]
   ],
   "expect": [
    "HeldHostsTest.aHostWithItsLaneOffNamesOnlyWhatItHas",
    "aRowWrittenAfterARollbackIsNamedByTheHostThatHasItsUnit"
   ]
  },
  {
   "id": "1.19-any-unit-is-made-here",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "|| publication.checkpointReadable(unit)",
     "|| true"
    ]
   ],
   "expect": [
    "HeldHostsTest.aPublisherOfAStoredBuildDoesNotSayWhereTheBuildWasMade"
   ]
  },
  {
   "id": "1.21-naming-failure-is-thrown",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "            LOG.warn(\"the builds of an older run worker could not be given a host;",
     "            if (true) throw new IllegalStateException(failure);\n            LOG.warn(\"the builds of an older run worker could not be given a host;"
    ]
   ],
   "expect": [
    "HeldHostsTest.aRuntimeThatIsAwayDoesNotStopTheStart"
   ]
  },
  {
   "id": "1.26-any-name-is-valid",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/RunHost.java",
     "if (!HostPlace.isValid(host)) {",
     "if (false) {"
    ]
   ],
   "expect": [
    "RunHostTest.refusesANameWithOtherSignsAndDoesNotRepeatIt"
   ]
  },
  {
   "id": "1.30-no-time-limit",
   "tests": ":spire-runtime-docker:test --rerun --tests *.DaemonIdTest --tests *.DaemonIdIT",
   "edits": [
    [
     "spire-runtime-docker/src/main/java/dev/codespire/runtime/docker/DaemonId.java",
     "asked.get(limit.toMillis(), TimeUnit.MILLISECONDS)",
     "asked.get()"
    ],
    [
     "spire-runtime-docker/src/main/java/dev/codespire/runtime/docker/DaemonId.java",
     "        } catch (TimeoutException silent) {\n            asked.cancel(true);\n            LOG.log(System.Logger.Level.WARNING, \"the daemon did not say its id within \" + limit);\n",
     ""
    ]
   ],
   "expect": [
    "DaemonIdTest.aDaemonThatIsSilentIsNotWaitedForForEver"
   ]
  },
  {
   "id": "1.31-daemon-id-is-fixed",
   "tests": ":spire-runtime-docker:test --rerun --tests *.DaemonIdTest --tests *.DaemonIdIT",
   "edits": [
    [
     "spire-runtime-docker/src/main/java/dev/codespire/runtime/docker/DockerRunRuntime.java",
     "client.infoCmd().exec().getId()",
     "\"TEST-fixed\""
    ]
   ],
   "expect": [
    "DaemonIdIT.theDaemonNamesItself"
   ]
  },
  {
   "id": "1.35-start-names-nothing",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "        nameOldRows();\n        KnownHosts.warn",
     "        KnownHosts.warn"
    ]
   ],
   "expect": [
    "HeldHostsTest.theStartNamesTheOldRows"
   ]
  },
  {
   "id": "1.36-start-warns-nothing",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "WithoutAHost(dataSource, host);\n        warnAboutAnotherName();\n",
     "WithoutAHost(dataSource, host);\n"
    ]
   ],
   "expect": [
    "HeldHostsTest.theStartWarnsAboutAnotherName"
   ]
  },
  {
   "id": "1.38-nameAll-asks-every-arm",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/KnownHosts.java",
     "WHERE o.held_by=? AND o.held_on<>?",
     "WHERE (true OR o.held_by=?) AND o.held_on<>?"
    ]
   ],
   "expect": [
    "HeldHostsTest.namesTheOldRowsOfItsArm"
   ]
  },
  {
   "id": "1.5-retired-ignores-released",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldRemovals.java",
     "if (worker.store.released(id)) {\n            worker.leases.release(id);\n            LiveSecrets",
     "worker.store.released(id);\n        if (true) {\n            worker.leases.release(id);\n            LiveSecrets"
    ]
   ],
   "expect": [
    "TwoHostsRowsTest.anotherHostDoesNotRecordARetiredOrAPublishedBuildAsRemoved"
   ]
  },
  {
   "id": "1.6-published-ignores-released",
   "tests": ":spire-run-worker:test --rerun --tests *.TwoHostsRowsTest --tests *.HeldHostsTest --tests *.HeldRetentionTest --tests *.HeldObjectsTest --tests *.RunHostTest --tests *.RefusedBeforeTheChannelsTest --tests *.OtherArmTest --tests *.WorkRunStoreRetentionTest --tests *.WorkRunStoreTest --tests *.WorkerRuntimesTest --tests *.UnfinishedWorkTest --tests *.KnownHostsTest --tests *.HeldHostsSilentRuntimeTest --tests *.UnnamedBuildTest",
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldRemovals.java",
     "if (worker.store.released(id)) {\n            worker.leases.release(id);\n        }",
     "worker.store.released(id);\n        if (true) {\n            worker.leases.release(id);\n        }"
    ]
   ],
   "expect": [
    "TwoHostsRowsTest.anotherHostDoesNotRecordARetiredOrAPublishedBuildAsRemoved"
   ]
  }
 ]
};
