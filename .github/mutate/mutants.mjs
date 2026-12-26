export const G={
 "fresh1": [
  {
   "id": "2.73-old-row-of-heartbeats",
   "tests": ":spire-run-worker:test --tests *.TwoHosts*Test --tests *.HeartbeatLivenessTest --tests *.OtherHostsPublicationTest --tests *.HeldHostsTest",
   "expect": [
    "HeartbeatLivenessTest.aHeartbeatThatComesDuringTheQuestionIsSeenWholeOrNotAtAll"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeartbeatLiveness.java",
     "        Instant now = clock.instant();\n        Beats seen = beats.get();\n        return isSteady(seen, now) && !seen.steadySince().plus(time)",
     "        Instant since = beats.get().steadySince();\n        Instant now = clock.instant();\n        Beats seen = beats.get();\n        return isSteady(seen, now) && !since.plus(time)"
    ]
   ]
  },
  {
   "id": "2.74-removal-locks-every-host",
   "tests": ":spire-run-worker:test --tests *.TwoHosts*Test --tests *.HeartbeatLivenessTest --tests *.OtherHostsPublicationTest --tests *.HeldHostsTest",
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
   "tests": ":spire-run-worker:test --tests *.TwoHosts*Test --tests *.HeartbeatLivenessTest --tests *.OtherHostsPublicationTest --tests *.HeldHostsTest",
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
   "tests": ":spire-run-worker:test --tests *.TwoHosts*Test --tests *.HeartbeatLivenessTest --tests *.OtherHostsPublicationTest --tests *.HeldHostsTest",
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
   "tests": ":spire-run-worker:test --tests *.TwoHosts*Test --tests *.HeartbeatLivenessTest --tests *.OtherHostsPublicationTest --tests *.HeldHostsTest",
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
  },
  {
   "id": "2.78-guest-removal-locks-all",
   "tests": ":spire-run-worker:test --tests *.TwoHosts*Test --tests *.HeartbeatLivenessTest --tests *.OtherHostsPublicationTest --tests *.HeldHostsTest",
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
   "tests": ":spire-run-worker:test --tests *.TwoHosts*Test --tests *.HeartbeatLivenessTest --tests *.OtherHostsPublicationTest --tests *.HeldHostsTest",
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
   "tests": ":spire-run-worker:test --tests *.TwoHosts*Test --tests *.HeartbeatLivenessTest --tests *.OtherHostsPublicationTest --tests *.HeldHostsTest",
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
  }
 ],
 "fresh2": [
  {
   "id": "2.81-stop-locks-all",
   "tests": ":spire-run-worker:test --tests *.TwoHosts*Test --tests *.HeartbeatLivenessTest --tests *.OtherHostsPublicationTest --tests *.HeldHostsTest",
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
  },
  {
   "id": "2.82-old-publisher-stays",
   "tests": ":spire-run-worker:test --tests *.TwoHosts*Test --tests *.HeartbeatLivenessTest --tests *.OtherHostsPublicationTest --tests *.HeldHostsTest",
   "expect": [
    "TwoHostsGiveBackTest.theOldPublisherOfThisHostGoesBeforeItsNextOneIsMade",
    "TwoHostsGiveBackTest.aPermitIsNotClaimedWhileTheOldPublisherOfThisHostStays"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldPublication.java",
     "            if (!publication.unitOutlivesItsWork()) {\n                worker.declined.clearEarlier(request, (binding, permit) -> publication.takeBackPermit(handle, binding, permit));\n            }\n",
     ""
    ]
   ]
  },
  {
   "id": "2.83-open-permit-counts-as-left",
   "tests": ":spire-run-worker:test --tests *.TwoHosts*Test --tests *.HeartbeatLivenessTest --tests *.OtherHostsPublicationTest --tests *.HeldHostsTest",
   "expect": [
    "TwoHostsGiveBackTest.thePublisherOfAnOpenPermitIsNeverTakenAway"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/LeftPermits.java",
     " AND state='ready' AND permit_issued_at IS NOT NULL",
     " AND permit_issued_at IS NOT NULL"
    ]
   ]
  },
  {
   "id": "2.84-any-host-calls-it-gone",
   "tests": ":spire-run-worker:test --tests *.TwoHosts*Test --tests *.HeartbeatLivenessTest --tests *.OtherHostsPublicationTest --tests *.HeldHostsTest",
   "expect": [
    "OtherHostsPublicationTest.aPublicationFromAStoreThatNamesNoHostIsReadWhereItsPublisherIs"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "\"(COALESCE(published_on=?,\" + HeldHosts.IS_HERE + \" AND \" + READS_THE_DISK\n            + \") OR updated_at < \"",
     "\"(\" + PUBLISHER_MAY_BE_HERE + \" OR updated_at < \""
    ]
   ]
  },
  {
   "id": "2.85-start-names-a-store-publisher",
   "tests": ":spire-run-worker:test --tests *.TwoHosts*Test --tests *.HeartbeatLivenessTest --tests *.OtherHostsPublicationTest --tests *.HeldHostsTest",
   "expect": [
    "TwoHostsGiveBackTest.[1] true",
    "TwoHostsGiveBackTest.[2] false"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     " OR \" + UnfinishedRows.READS_THE_DISK + \"))\"",
     " OR true))\""
    ]
   ]
  },
  {
   "id": "2.86-list-has-a-living-host",
   "tests": ":spire-run-worker:test --tests *.TwoHosts*Test --tests *.HeartbeatLivenessTest --tests *.OtherHostsPublicationTest --tests *.HeldHostsTest",
   "expect": [
    "TwoHostsGuestGuardsTest.aHostThatIsBackKeepsItsSilentPublication"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "HeldBuildRows.LONG_SILENT + \" AND \"\n            + KnownHosts.PUBLISHING_HOST_IS_SILENT + \")\\n\"",
     "HeldBuildRows.LONG_SILENT + \")\\n\""
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnfinishedRows.java",
     "host.armOfDropped(), stale, stale, stale}",
     "host.armOfDropped(), stale, stale}"
    ]
   ]
  },
  {
   "id": "2.87-end-of-a-living-host",
   "tests": ":spire-run-worker:test --tests *.TwoHosts*Test --tests *.HeartbeatLivenessTest --tests *.OtherHostsPublicationTest --tests *.HeldHostsTest",
   "expect": [
    "TwoHostsGuestGuardsTest.aHostThatIsBackKeepsItsSilentPublication"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PublicationPlaces.java",
     " + \" AND \" + KnownHosts.PUBLISHING_HOST_IS_SILENT;",
     ";"
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/PublicationPlaces.java",
     "                    ps.setTimestamp(8, Timestamp.from(staleBefore));\n",
     ""
    ]
   ]
  },
  {
   "id": "2.88-heartbeat-without-its-host",
   "tests": ":spire-run-worker:test --tests *.TwoHosts*Test --tests *.HeartbeatLivenessTest --tests *.OtherHostsPublicationTest --tests *.HeldHostsTest",
   "expect": [
    "TwoHostsGuestGuardsTest.aStartAndAHeartbeatAreSignsOfLifeOfTheirHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/CheckHeartbeat.java",
     "            if (host.isNamed()) {\n                write(ofTheHost, host.id());\n            }\n",
     ""
    ]
   ]
  }
 ],
 "fresh3": [
  {
   "id": "2.89-start-is-no-sign-of-life",
   "tests": ":spire-run-worker:test --tests *.TwoHosts*Test --tests *.HeartbeatLivenessTest --tests *.OtherHostsPublicationTest --tests *.HeldHostsTest",
   "expect": [
    "TwoHostsGuestGuardsTest.aStartAndAHeartbeatAreSignsOfLifeOfTheirHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/KnownHosts.java",
     "DO UPDATE SET seen_at=now()",
     "DO NOTHING"
    ]
   ]
  },
  {
   "id": "2.90-guest-goes-under-a-check",
   "tests": ":spire-run-worker:test --tests *.TwoHosts*Test --tests *.HeartbeatLivenessTest --tests *.OtherHostsPublicationTest --tests *.HeldHostsTest",
   "expect": [
    "TwoHostsRemovalTest.aGuestStaysWhileACheckUnderAnotherNameRunsOnItsDaemon"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/GuestUnits.java",
     "        if (worker.users.isCheckedHere(publication, unit)) {\n            return false; // Begun since the rows were read, by a worker that has the old name of this host.\n        }\n",
     ""
    ]
   ]
  },
  {
   "id": "2.91a-retired-goes-under-a-check",
   "tests": ":spire-run-worker:test --tests *.TwoHosts*Test --tests *.HeartbeatLivenessTest --tests *.OtherHostsPublicationTest --tests *.HeldHostsTest",
   "expect": [
    "TwoHostsRemovalTest.aBuildStaysWhileACheckUnderAnotherNameRunsOnItsDaemon"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldRemovals.java",
     "            if (isLeftToItsCheck(handle)) {\n                return;\n            }\n            remove(handle, publicationKey);",
     "            remove(handle, publicationKey);"
    ]
   ]
  },
  {
   "id": "2.91b-published-goes-under-a-check",
   "tests": ":spire-run-worker:test --tests *.TwoHosts*Test --tests *.HeartbeatLivenessTest --tests *.OtherHostsPublicationTest --tests *.HeldHostsTest",
   "expect": [
    "TwoHostsRemovalTest.aBuildStaysWhileACheckUnderAnotherNameRunsOnItsDaemon"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldRemovals.java",
     "            if (isLeftToItsCheck(handle)) {\n                return;\n            }\n            remove(handle, held.",
     "            remove(handle, held."
    ]
   ]
  },
  {
   "id": "2.92-dead-check-keeps-a-guest",
   "tests": ":spire-run-worker:test --tests *.TwoHosts*Test --tests *.HeartbeatLivenessTest --tests *.OtherHostsPublicationTest --tests *.HeldHostsTest",
   "expect": [
    "TwoHostsRemovalTest.aGuestStaysWhileACheckUnderAnotherNameRunsOnItsDaemon"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildUsers.java",
     "state='running'\"\n            + \" AND NOT (\" + HeldBuildRows.OWNER_IS_SILENT + \")\";",
     "state='running'\";"
    ],
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldBuildUsers.java",
     "            ps.setDouble(2, staleAfterSeconds);\n",
     ""
    ]
   ]
  },
  {
   "id": "2.94-start-names-none-in-a-namespace",
   "tests": ":spire-run-worker:test --tests *.TwoHosts*Test --tests *.HeartbeatLivenessTest --tests *.OtherHostsPublicationTest --tests *.HeldHostsTest",
   "expect": [
    "TwoHostsGiveBackTest.aStartNamesThePublisherWhereNoOtherHostPublishesItsBuilds"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "(held_by IS DISTINCT FROM ? OR",
     "(false AND held_by IS DISTINCT FROM ? OR"
    ]
   ]
  },
  {
   "id": "2.93-docker-lists-no-check",
   "tests": ":spire-runtime-docker:test --tests *.DockerVerifyIT",
   "expect": [
    "DockerVerifyIT.verifyResourcesKeepTheUnitHeldAndAreNeverItsHandle"
   ],
   "edits": [
    [
     "spire-runtime-docker/src/main/java/dev/codespire/runtime/docker/DockerVerifyUnits.java",
     "return client.listContainersCmd().withShowAll(true)\n                .withLabelFilter(Map.of(DockerRunRuntime.RUN_ID_LABEL, handle.runId(),\n                        DockerRunRuntime.ROLE_LABEL, DockerRunRuntime.VERIFY))\n                .exec().stream().map(container -> UUID.fromString(container.getLabels().get(DockerRunRuntime.VERIFY_ATTEMPT_LABEL)))\n                .distinct().toList();",
     "return List.of();"
    ]
   ]
  }
 ],
 "fresh4": [
  {
   "id": "2.95-stop-waits-for-a-row",
   "tests": ":spire-run-worker:test --tests *.TwoHosts*Test --tests *.HeartbeatLivenessTest --tests *.OtherHostsPublicationTest --tests *.HeldHostsTest",
   "expect": [
    "TwoHostsRowsTest.anotherHostGoesOnWhileThisOneStopsABuild"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/WorkRunStore.java",
     "BuildTransaction.under(dataSource, c -> { }, ",
     "BuildTransaction.committed(dataSource, "
    ]
   ]
  },
  {
   "id": "2.96-give-back-keeps-the-host",
   "tests": ":spire-run-worker:test --tests *.TwoHosts*Test --tests *.HeartbeatLivenessTest --tests *.OtherHostsPublicationTest --tests *.HeldHostsTest",
   "expect": [
    "TwoHostsGiveBackTest.aClaimOfAnOlderWorkerAfterAGiveBackNamesNoHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/DeclinedPermits.java",
     ",published_on=NULL",
     ""
    ]
   ]
  },
  {
   "id": "2.97-give-back-forgets-the-host",
   "tests": ":spire-run-worker:test --tests *.TwoHosts*Test --tests *.HeartbeatLivenessTest --tests *.OtherHostsPublicationTest --tests *.HeldHostsTest",
   "expect": [
    "OtherHostsPublicationTest.aPermitOfAStoredBuildThatWasGivenBackIsClearedOnTheHostThatHadIt",
    "TwoHostsGiveBackTest.aClaimOfAnOlderWorkerAfterAGiveBackNamesNoHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/DeclinedPermits.java",
     "given_back_on=published_on,",
     ""
    ]
   ]
  },
  {
   "id": "2.98-rename-without-given-back",
   "tests": ":spire-run-worker:test --tests *.TwoHosts*Test --tests *.HeartbeatLivenessTest --tests *.OtherHostsPublicationTest --tests *.HeldHostsTest",
   "expect": [
    "HeldHostsTest.warnsWhenEveryOpenRowNamesAnotherHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/HeldHosts.java",
     "                        \"UPDATE runworker.work_run SET given_back_on='%1$s' WHERE given_back_on='%2$s';\",\n",
     ""
    ]
   ]
  },
  {
   "id": "2.99-unsteady-worker-ends-it",
   "tests": ":spire-run-worker:test --tests *.TwoHosts*Test --tests *.HeartbeatLivenessTest --tests *.OtherHostsPublicationTest --tests *.HeldHostsTest",
   "expect": [
    "TwoHostsGuestGuardsTest.aWorkerThatJustCameBackLeavesAPublisherThatCanBeOnAnyHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnseenPublication.java",
     "        if (!isSteady() && namesNoHost(result.runId())) {\n            worker.leases.disown(result.runId());\n            return;\n        }\n",
     ""
    ]
   ]
  },
  {
   "id": "2.100-unsteady-worker-keeps-the-lease",
   "tests": ":spire-run-worker:test --tests *.TwoHosts*Test --tests *.HeartbeatLivenessTest --tests *.OtherHostsPublicationTest --tests *.HeldHostsTest",
   "expect": [
    "TwoHostsGuestGuardsTest.aWorkerThatJustCameBackLeavesAPublisherThatCanBeOnAnyHost"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/UnseenPublication.java",
     "            worker.leases.disown(result.runId());\n            return;\n",
     "            return;\n"
    ]
   ]
  },
  {
   "id": "2.101-disk-goes-under-a-check",
   "tests": ":spire-run-worker:test --tests *.TwoHosts*Test --tests *.HeartbeatLivenessTest --tests *.OtherHostsPublicationTest --tests *.HeldHostsTest",
   "expect": [
    "TwoHostsRemovalTest.aDiskStaysWhileACheckUnderAnotherNameRunsOnItsDaemon"
   ],
   "edits": [
    [
     "spire-run-worker/src/main/java/dev/codespire/runworker/StoredWork.java",
     "!worker.users.isCheckedHere(publication, unit) && ",
     ""
    ]
   ]
  }
 ]
};
