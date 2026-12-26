export const G={
 "locks-1": [
  {
   "id": "2.74-removal-locks-every-host",
   "tests": ":spire-run-worker:test --tests *.TwoHostsRemovalTest --tests *.TwoHostsGuestGuardsTest --tests *.TwoNamesOnOneDaemonTest",
   "expect": [
    "TwoHostsRemovalTest.anotherHostPublishesDuringTheRemovalOfAGuest",
    "TwoHostsRemovalTest.anotherHostChecksAndBuildsOnDuringTheRemovalOfAGuest",
    "TwoHostsRemovalTest.anotherHostTakesTheNextPermitWhileThePublisherOfTheLastOneIsRemoved",
    "TwoHostsRemovalTest.anotherHostPublishesWhileTheDiskIsRemoved",
    "TwoHostsRemovalTest.anotherHostPublishesDuringAStop",
    "TwoHostsGuestGuardsTest.theDaemonIsAskedOnceBeforeTheLock"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "        if (hasOwnRemovals(host)) {\n            lockAlone(removal, host, heldRunId);\n        } else {\n            lock(removal, heldRunId);\n        }\n",
     "        lock(removal, heldRunId);\n"
    ]
   ]
  },
  {
   "id": "2.75-removal-locks-one-host-always",
   "tests": ":spire-run-worker:test --tests *.TwoHostsRemovalTest --tests *.TwoHostsGuestGuardsTest --tests *.TwoNamesOnOneDaemonTest",
   "expect": [
    "TwoHostsRemovalTest.aHostThatKeepsItsUnitsLocksTheBuildItself"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "        if (hasOwnRemovals(host)) {\n            lockAlone(removal, host, heldRunId);\n        } else {\n            lock(removal, heldRunId);\n        }\n",
     "        lockAlone(removal, host, heldRunId);\n"
    ]
   ]
  },
  {
   "id": "2.76-permit-takes-no-host-lock",
   "tests": ":spire-run-worker:test --tests *.TwoHostsRemovalTest --tests *.TwoHostsGuestGuardsTest --tests *.TwoNamesOnOneDaemonTest",
   "expect": [
    "TwoHostsRemovalTest.aUserOnTheSameHostWaitsForTheRemoval"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkPublicationClaims.java",
     "            HeldBuildRows.lockHere(c, host, request.runId());\n",
     ""
    ]
   ]
  },
  {
   "id": "2.77-use-takes-no-host-lock",
   "tests": ":spire-run-worker:test --tests *.TwoHostsRemovalTest --tests *.TwoHostsGuestGuardsTest --tests *.TwoNamesOnOneDaemonTest",
   "expect": [
    "TwoHostsGuestGuardsTest.theDaemonIsAskedOnceBeforeTheLock"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "        lockHere(claim, host, heldRunId);\n",
     ""
    ]
   ]
  }
 ],
 "locks-2": [
  {
   "id": "2.78-guest-removal-locks-all",
   "tests": ":spire-run-worker:test --tests *.TwoHostsRemovalTest --tests *.TwoHostsGuestGuardsTest --tests *.TwoNamesOnOneDaemonTest",
   "expect": [
    "TwoHostsRemovalTest.anotherHostPublishesDuringTheRemovalOfAGuest"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestRows.java",
     "HeldBuildRows.lockForRemoval(c, host, guest.runId())",
     "HeldBuildRows.lock(c, guest.runId())"
    ]
   ]
  },
  {
   "id": "2.79-give-back-locks-all",
   "tests": ":spire-run-worker:test --tests *.TwoHostsRemovalTest --tests *.TwoHostsGuestGuardsTest --tests *.TwoNamesOnOneDaemonTest",
   "expect": [
    "TwoHostsRemovalTest.anotherHostTakesTheNextPermitWhileThePublisherOfTheLastOneIsRemoved"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/DeclinedPermits.java",
     "HeldBuildRows.lockForRemoval(c, host, runId);",
     "HeldBuildRows.lock(c, runId);"
    ]
   ]
  },
  {
   "id": "2.80-disk-removal-locks-all",
   "tests": ":spire-run-worker:test --tests *.TwoHostsRemovalTest --tests *.TwoHostsGuestGuardsTest --tests *.TwoNamesOnOneDaemonTest",
   "expect": [
    "TwoHostsRemovalTest.anotherHostPublishesWhileTheDiskIsRemoved"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldDisks.java",
     "HeldBuildRows.lockForRemoval(c, host, runId);",
     "HeldBuildRows.lock(c, runId);"
    ]
   ]
  },
  {
   "id": "2.81-stop-locks-all",
   "tests": ":spire-run-worker:test --tests *.TwoHostsRemovalTest --tests *.TwoHostsGuestGuardsTest --tests *.TwoNamesOnOneDaemonTest",
   "expect": [
    "TwoHostsRemovalTest.anotherHostPublishesDuringAStop"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldStops.java",
     "HeldBuildRows.lockForRemoval(c, host, heldRunId)",
     "HeldBuildRows.lock(c, heldRunId)"
    ]
   ]
  }
 ],
 "names": [
  {
   "id": "2.102-daemon-is-not-locked",
   "tests": ":spire-run-worker:test --tests *.TwoNamesOnOneDaemonTest --tests *.RunHostTest",
   "expect": [
    "TwoNamesOnOneDaemonTest.aPublicationWaitsForTheRemovalOfAGuestUnderTheOtherName",
    "TwoNamesOnOneDaemonTest.aPublicationWaitsForTheDiskThatGoesUnderTheOtherName",
    "TwoNamesOnOneDaemonTest.aPublicationWaitsForAStopUnderTheOtherName"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "ps.setString(3, host.daemon());",
     "ps.setString(3, null);"
    ]
   ]
  },
  {
   "id": "2.103-name-is-not-locked",
   "tests": ":spire-run-worker:test --tests *.TwoNamesOnOneDaemonTest --tests *.RunHostTest",
   "expect": [
    "TwoNamesOnOneDaemonTest.aWorkerThatDoesNotKnowItsDaemonWaitsForOneOfItsNameThatDoes"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildRows.java",
     "ps.setString(1, host.id());\n            ps.setString(2, heldRunId);\n            ps.setString(3",
     "ps.setString(1, null);\n            ps.setString(2, heldRunId);\n            ps.setString(3"
    ]
   ]
  },
  {
   "id": "2.104-daemon-is-forgotten",
   "tests": ":spire-run-worker:test --tests *.TwoNamesOnOneDaemonTest --tests *.RunHostTest",
   "expect": [
    "RunHostTest.theSettingReplacesTheMeasuredName",
    "TwoNamesOnOneDaemonTest.aPublicationWaitsForTheRemovalOfAGuestUnderTheOtherName",
    "TwoNamesOnOneDaemonTest.aPublicationWaitsForTheDiskThatGoesUnderTheOtherName",
    "TwoNamesOnOneDaemonTest.aPublicationWaitsForAStopUnderTheOtherName"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/RunHost.java",
     "daemon = measured.orElse(null);",
     "daemon = null;"
    ]
   ]
  },
  {
   "id": "2.105-no-warning",
   "tests": ":spire-run-worker:test --tests *.TwoNamesOnOneDaemonTest --tests *.RunHostTest",
   "expect": [
    "RunHostTest.aDaemonThatDoesNotSayWhoItIsGivesAWarningAndNoRefusal"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/RunHost.java",
     "        if (daemon == null && armOfDropped() != null) {\n            LOG.warnf(\"the runtime of %s did not say who it is; never run a second worker on it with another name\", id);\n        }\n",
     ""
    ]
   ]
  },
  {
   "id": "2.106-disk-goes-under-a-new-check",
   "tests": ":spire-run-worker:test --tests *.TwoNamesOnOneDaemonTest --tests *.RunHostTest",
   "expect": [
    "TwoNamesOnOneDaemonTest.aDiskStaysForACheckThatWasJustClaimedUnderTheOtherName"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldDisks.java",
     "!HeldBuildRows.isBeingChecked(c, runId, staleAfterSeconds) && ",
     ""
    ]
   ]
  },
  {
   "id": "1.27-setting-is-ignored",
   "tests": ":spire-run-worker:test --tests *.TwoNamesOnOneDaemonTest --tests *.RunHostTest",
   "expect": [
    "RunHostTest.theSettingReplacesTheMeasuredName"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/RunHost.java",
     "setting.map(String::strip).filter(text -> !text.isEmpty()).or(() -> measured)",
     "measured"
    ]
   ]
  }
 ],
 "rows": [
  {
   "id": "2.107-named-row-ends-by-its-age",
   "tests": ":spire-run-worker:test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.TwoHostsGiveBackTest --tests *.TwoHostsGuestGuardsTest --tests *.HeldUnstartedPublicationTest",
   "expect": [
    "NamedMeanwhileTest.aNameAfterTheClaimStopsTheEndOfAnOldRowToo"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "\"COALESCE(published_on=?,(\" + HeldHosts.IS_HERE + \" AND \" + READS_THE_DISK\n            + \") OR updated_at < \" + HeldBuildRows.LONG_AGO + \")\"",
     "\"(COALESCE(published_on=?,(\" + HeldHosts.IS_HERE + \" AND \" + READS_THE_DISK\n            + \")) OR updated_at < \" + HeldBuildRows.LONG_AGO + \")\""
    ]
   ]
  },
  {
   "id": "2.108-named-row-is-taken-by-its-age",
   "tests": ":spire-run-worker:test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.TwoHostsGiveBackTest --tests *.TwoHostsGuestGuardsTest --tests *.HeldUnstartedPublicationTest",
   "expect": [
    "NamedMeanwhileTest.anOldUnstartedPublicationIsNotEndedByAHostThatIsNotItsOwn"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "\" AND COALESCE(published_on=?,\" + IS_NOT_KNOWN_ELSEWHERE + \" OR \"\n                    + HeldBuildRows.LONG_SILENT + \")\"",
     "\" AND (COALESCE(published_on=?,\" + IS_NOT_KNOWN_ELSEWHERE + \") OR \"\n                    + HeldBuildRows.LONG_SILENT + \")\""
    ]
   ]
  },
  {
   "id": "2.84-any-host-calls-it-gone",
   "tests": ":spire-run-worker:test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.TwoHostsGiveBackTest --tests *.TwoHostsGuestGuardsTest --tests *.HeldUnstartedPublicationTest",
   "expect": [
    "OtherHostsPublicationTest.aPublicationFromAStoreThatNamesNoHostIsReadWhereItsPublisherIs"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "\"COALESCE(published_on=?,(\" + HeldHosts.IS_HERE + \" AND \" + READS_THE_DISK\n            + \") OR updated_at < \"",
     "\"COALESCE(published_on=?,\" + IS_NOT_KNOWN_ELSEWHERE + \" OR updated_at < \""
    ]
   ]
  },
  {
   "id": "2.59-host-of-the-disk-is-ignored",
   "tests": ":spire-run-worker:test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.TwoHostsGiveBackTest --tests *.TwoHostsGuestGuardsTest --tests *.HeldUnstartedPublicationTest",
   "expect": [
    "OtherHostsPublicationTest.aPublicationFromTheDiskThatNamesNoHostIsLeftToTheHostOfTheBuild",
    "OtherHostsPublicationTest.aStoredBuildThatIsPublishedFromTheDiskAndNamesNoHostIsLeftToItsHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "\" AND COALESCE(published_on=?,\" + IS_NOT_KNOWN_ELSEWHERE + \" OR \"\n                    + HeldBuildRows.LONG_SILENT + \")\"",
     "\" AND COALESCE(published_on=?,true OR \" + IS_NOT_KNOWN_ELSEWHERE + \" OR \"\n                    + HeldBuildRows.LONG_SILENT + \")\""
    ]
   ]
  },
  {
   "id": "2.60-long-silence-ends-nothing",
   "tests": ":spire-run-worker:test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.TwoHostsGiveBackTest --tests *.TwoHostsGuestGuardsTest --tests *.HeldUnstartedPublicationTest",
   "expect": [
    "OtherHostsPublicationTest.aLongSilenceEndsAPublicationThatNamesNoHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "\" AND COALESCE(published_on=?,\" + IS_NOT_KNOWN_ELSEWHERE + \" OR \"\n                    + HeldBuildRows.LONG_SILENT + \")\"",
     "\" AND COALESCE(published_on=?,\" + IS_NOT_KNOWN_ELSEWHERE + \" OR false AND \"\n                    + HeldBuildRows.LONG_SILENT + \")\""
    ]
   ]
  },
  {
   "id": "2.61-own-host-has-it-not",
   "tests": ":spire-run-worker:test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.TwoHostsGiveBackTest --tests *.TwoHostsGuestGuardsTest --tests *.HeldUnstartedPublicationTest",
   "expect": [
    "OtherHostsPublicationTest.aPublicationFromTheDiskThatNamesNoHostIsLeftToTheHostOfTheBuild",
    "OtherHostsPublicationTest.aStoredBuildThatIsPublishedFromTheDiskAndNamesNoHostIsLeftToItsHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "IS_NOT_KNOWN_ELSEWHERE = \"(\" + HeldHosts.IS_HERE",
     "IS_NOT_KNOWN_ELSEWHERE = \"((\" + HeldHosts.IS_HERE + \" AND false)\""
    ]
   ]
  },
  {
   "id": "2.62-no-host-is-nobodys",
   "tests": ":spire-run-worker:test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.TwoHostsGiveBackTest --tests *.TwoHostsGuestGuardsTest --tests *.HeldUnstartedPublicationTest",
   "expect": [
    "OtherHostsPublicationTest.aBuildWithoutAHostIsSettledByItsArmAfterALongSilence"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "\" OR held_on IS NULL OR (stored_at",
     "\" OR (stored_at"
    ]
   ]
  },
  {
   "id": "2.63-store-is-left-to-the-host",
   "tests": ":spire-run-worker:test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.TwoHostsGiveBackTest --tests *.TwoHostsGuestGuardsTest --tests *.HeldUnstartedPublicationTest",
   "expect": [
    "OtherHostsPublicationTest.aPublicationFromAStoreThatNamesNoHostIsReadWhereItsPublisherIs"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "(stored_at IS NOT NULL AND publish_from IS DISTINCT FROM 'DISK'))\"",
     "(false AND stored_at IS NOT NULL AND publish_from IS DISTINCT FROM 'DISK'))\""
    ]
   ]
  },
  {
   "id": "2.64-disk-of-a-stored-build-is-anywhere",
   "tests": ":spire-run-worker:test --tests *.OtherHostsPublicationTest --tests *.NamedMeanwhileTest --tests *.UnfinishedWorkTest --tests *.HeldPublicationRowTest --tests *.TwoHostsGiveBackTest --tests *.TwoHostsGuestGuardsTest --tests *.HeldUnstartedPublicationTest",
   "expect": [
    "OtherHostsPublicationTest.aStoredBuildThatIsPublishedFromTheDiskAndNamesNoHostIsLeftToItsHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "(stored_at IS NOT NULL AND publish_from IS DISTINCT FROM 'DISK'))\"",
     "(stored_at IS NOT NULL))\""
    ]
   ]
  }
 ]
};
