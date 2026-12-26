export const G={
 "script": [
  {
   "id": "6.1-worker-lacks-a-variable",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "has the variables of compose.ghcr.yml",
    "gives them the same values"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.worker.yml",
     "      SPIRE_RUN_AGENT_MAX_TASKS: ${SPIRE_RUN_AGENT_MAX_TASKS:-512}\n",
     ""
    ]
   ]
  },
  {
   "id": "6.2-value-is-not-passed-on",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "gives them the same values (each.env)"
   ],
   "count": 1,
   "edits": [
    [
     "deploy/compose.worker.yml",
     "${SPIRE_RUN_AGENT_CPU_MILLIS:-2000}",
     "2000"
    ]
   ]
  },
  {
   "id": "6.3-first-host-has-a-new-variable",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "has the variables of compose.ghcr.yml",
    "gives them the same values"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.ghcr.yml",
     "      SPIRE_OIDC_CLIENT_ID: spire-run-worker\n",
     "      SPIRE_OIDC_CLIENT_ID: spire-run-worker\n      SPIRE_TEST_NEW: TEST\n"
    ]
   ]
  },
  {
   "id": "6.4-waits-for-a-service-ENDS-UNCLEAR-AT-THE-FIRST-RENDER",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [],
   "count": 0,
   "edits": [
    [
     "deploy/compose.worker.yml",
     "    restart: unless-stopped\n",
     "    restart: unless-stopped\n    depends_on: [postgres]\n"
    ]
   ]
  },
  {
   "id": "6.5-other-broker-port",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "its broker is the first host"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.worker.yml",
     "KAFKA_BOOTSTRAP_SERVERS: ${SPIRE_SHARED_ADDRESS:?the private address of the first host}:34792",
     "KAFKA_BOOTSTRAP_SERVERS: ${SPIRE_SHARED_ADDRESS:?the private address of the first host}:9092"
    ]
   ]
  },
  {
   "id": "6.6-keycloak-name-leads-here",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "the name of the bundled Keycloak leads to the first host"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.worker.yml",
     "\"host.docker.internal:${SPIRE_SHARED_ADDRESS:?the private address of the first host}\"",
     "\"host.docker.internal:host-gateway\""
    ]
   ]
  },
  {
   "id": "6.7-database-on-every-address",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "opens two more ports, on one address"
   ],
   "count": 2,
   "edits": [
    [
     "deploy/compose.shared.yml",
     "\"${SPIRE_SHARED_ADDRESS:?set in .env}:34732:5432\"",
     "\"34732:5432\""
    ]
   ]
  },
  {
   "id": "6.8-shared-address-has-a-default",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "starts without SPIRE_SHARED_ADDRESS"
   ],
   "count": 2,
   "edits": [
    [
     "deploy/compose.shared.yml",
     "SHARED://${SPIRE_SHARED_ADDRESS:?set in .env}",
     "SHARED://${SPIRE_SHARED_ADDRESS:-0.0.0.0}"
    ],
    [
     "deploy/compose.shared.yml",
     "\"${SPIRE_SHARED_ADDRESS:?set in .env}:34792:19092\"",
     "\"${SPIRE_SHARED_ADDRESS:-0.0.0.0}:34792:19092\""
    ],
    [
     "deploy/compose.shared.yml",
     "\"${SPIRE_SHARED_ADDRESS:?set in .env}:34732:5432\"",
     "\"${SPIRE_SHARED_ADDRESS:-0.0.0.0}:34732:5432\""
    ]
   ]
  },
  {
   "id": "6.9-other-broker-memory",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "changes only the listeners of the broker of compose.ghcr.yml"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.ghcr.yml",
     "--memory=1G",
     "--memory=2G"
    ]
   ]
  },
  {
   "id": "6.10-inner-listener-is-lost",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "and adds one"
   ],
   "count": 2,
   "edits": [
    [
     "deploy/compose.shared.yml",
     "INTERNAL://redpanda:9092,",
     ""
    ]
   ]
  },
  {
   "id": "6.11-first-host-alone-opens-the-database",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "compose.ghcr.yml alone opens the dashboard and Keycloak only"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.ghcr.yml",
     "    image: postgres:18.4-alpine\n",
     "    image: postgres:18.4-alpine\n    ports: [\"34732:5432\"]\n"
    ]
   ]
  },
  {
   "id": "6.12-partitions-have-a-default",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "starts without SPIRE_RUN_TOPIC_PARTITIONS"
   ],
   "count": 2,
   "edits": [
    [
     "deploy/compose.shared.yml",
     "${SPIRE_RUN_TOPIC_PARTITIONS:?set it in .env to at least the number of run workers}",
     "${SPIRE_RUN_TOPIC_PARTITIONS:-1}"
    ]
   ]
  },
  {
   "id": "6.13-version-has-a-default",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "starts without SPIRE_VERSION"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.worker.yml",
     "${SPIRE_VERSION:?the same version as on the first host}",
     "${SPIRE_VERSION:-edge}"
    ]
   ]
  },
  {
   "id": "6.15-short-stop-script",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "same stop_grace_period"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.worker.yml",
     "    stop_grace_period: 90s\n",
     "    stop_grace_period: 10s\n"
    ]
   ]
  },
  {
   "id": "6.16-proxy-mode-script",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "same values (default.env)"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.worker.yml",
     "${SPIRE_RUN_CREDENTIAL_PROXY_MODE:-ALL}",
     "${SPIRE_RUN_CREDENTIAL_PROXY_MODE:-REVIEWS}"
    ]
   ]
  },
  {
   "id": "6.17-egress-mode-script",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "same values (default.env)"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.worker.yml",
     "${SPIRE_RUN_EGRESS_MODE:-report}",
     "${SPIRE_RUN_EGRESS_MODE:-off}"
    ]
   ]
  },
  {
   "id": "6.19-publisher-edge",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "gives them the same values (default.env)"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.worker.yml",
     "spire-publisher:${SPIRE_VERSION}}",
     "spire-publisher:edge}"
    ]
   ]
  },
  {
   "id": "6.20a-no-bridge",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "has the bridge spire-worker",
    "sets and removes the rule for"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.worker.yml",
     "\nnetworks:\n  default:\n    driver_opts:\n      # The firewall rule of this host lets only this bridge reach the first host (the guide, step 2). With another name the\n      # run worker reaches nothing. Never put a container of a run on this network.\n      com.docker.network.bridge.name: spire-worker\n",
     ""
    ]
   ]
  },
  {
   "id": "6.20b-other-bridge",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "has the bridge spire-worker",
    "sets and removes the rule for"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.worker.yml",
     "com.docker.network.bridge.name: spire-worker",
     "com.docker.network.bridge.name: spire-other"
    ]
   ]
  },
  {
   "id": "6.21-no-rule-on-the-first-host",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "sets and removes the rule for %i"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/README.md",
     "   PreUp = iptables -t raw -I PREROUTING ! -i %i -d 10.77.0.1 -p tcp -m multiport --dports 34792,34732 -j DROP\n",
     ""
    ]
   ]
  },
  {
   "id": "6.22-rule-stays-on-the-second-host",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "sets and removes the rule for spire-worker"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/README.md",
     "   PostDown = iptables -t raw -D PREROUTING ! -i spire-worker -d 10.77.0.1 -p tcp -m multiport --dports 34792,34732 -j DROP\n",
     ""
    ]
   ]
  },
  {
   "id": "6.23-rule-without-the-database",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "sets and removes the rule for spire-worker"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/README.md",
     "PreUp = iptables -t raw -I PREROUTING ! -i spire-worker -d 10.77.0.1 -p tcp -m multiport --dports 34792,34732 -j DROP",
     "PreUp = iptables -t raw -I PREROUTING ! -i spire-worker -d 10.77.0.1 -p tcp -m multiport --dports 34792 -j DROP"
    ]
   ]
  },
  {
   "id": "6.24a-shell-says-closed",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "the check of the guide gets its answer from the container"
   ],
   "count": 1,
   "edits": [
    [
     "deploy/README.md",
     "sudo docker run --rm alpine sh -c 'for port in 34767 34792 34732; do if nc -zw3 10.77.0.1 $port; then echo \"$port OPEN\"; else echo \"$port closed\"; fi; done'",
     "for port in 34767 34792 34732; do sudo docker run --rm alpine nc -zw3 10.77.0.1 $port && echo \"$port OPEN\" || echo \"$port closed\"; done"
    ]
   ]
  },
  {
   "id": "6.24b-no-port-that-must-be-open",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "the check of the guide gets its answer from the container"
   ],
   "count": 1,
   "edits": [
    [
     "deploy/README.md",
     "sudo docker run --rm alpine sh -c 'for port in 34767 34792 34732; do if nc -zw3 10.77.0.1 $port; then echo \"$port OPEN\"; else echo \"$port closed\"; fi; done'",
     "sudo docker run --rm alpine sh -c 'for port in 34792 34732; do if nc -zw3 10.77.0.1 $port; then echo \"$port OPEN\"; else echo \"$port closed\"; fi; done'"
    ]
   ]
  },
  {
   "id": "6.21b-no-rule-in-the-unit-NEW",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "the unit of the guide sets and removes the rule"
   ],
   "edits": [
    [
     "deploy/README.md",
     "ExecStart=/usr/sbin/iptables -t raw -I PREROUTING ! -i <allowed> -d 10.77.0.1 -p tcp -m multiport --dports 34792,34732 -j DROP\n",
     ""
    ]
   ]
  }
 ],
 "guide-1": [
  {
   "id": "6.32-list-with-a-run-that-goes-on",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideStatementsIT",
   "expect": [
    "GuideStatementsIT.theListHasOnlyTheRunsOfAWorkerThatIsGone"
   ],
   "edits": [
    [
     "deploy/README.md",
     "       AND NOT EXISTS (SELECT 1 FROM runworker.run_lease l WHERE l.run_id=r.run_id AND l.preserved_at IS NULL AND l.heartbeat_at >= now() - interval '10 minutes')\n",
     ""
    ]
   ]
  },
  {
   "id": "6.33-list-without-a-kept-run",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideStatementsIT",
   "expect": [
    "GuideStatementsIT.theListHasOnlyTheRunsOfAWorkerThatIsGone"
   ],
   "edits": [
    [
     "deploy/README.md",
     "l.preserved_at IS NULL AND ",
     ""
    ]
   ]
  },
  {
   "id": "6.34-checks-stay-open",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideStatementsIT",
   "expect": [
    "GuideStatementsIT.theRepairTakesOnlyTheBuildsOfTheLostHost"
   ],
   "edits": [
    [
     "deploy/README.md",
     "   UPDATE runworker.work_verify SET cleaned_at=now() WHERE ran_on='<lost>' AND cleaned_at IS NULL;\n",
     ""
    ]
   ]
  },
  {
   "id": "6.35-checks-of-every-host",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideStatementsIT",
   "expect": [
    "GuideStatementsIT.theRepairTakesOnlyTheBuildsOfTheLostHost"
   ],
   "edits": [
    [
     "deploy/README.md",
     "WHERE ran_on='<lost>' AND cleaned_at",
     "WHERE cleaned_at"
    ]
   ]
  },
  {
   "id": "6.25-end-without-the-search-path",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideStatementsIT",
   "expect": [
    "GuideStatementsIT.aRunOfTheLostHostIsEndedOnce"
   ],
   "edits": [
    [
     "deploy/README.md",
     "     SET search_path TO orchestrator;\n",
     ""
    ]
   ]
  }
 ],
 "guide-2": [
  {
   "id": "6.26-end-of-a-run-that-nobody-took",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideStatementsIT",
   "expect": [
    "GuideStatementsIT.aRunThatNoWorkerTookIsNotEnded"
   ],
   "edits": [
    [
     "deploy/README.md",
     "\n         AND EXISTS (SELECT 1 FROM runworker.run_claim c WHERE c.run_id=factory_run.run_id AND c.slot='execute')",
     ""
    ]
   ]
  },
  {
   "id": "6.27a-list-without-the-claim",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideStatementsIT",
   "expect": [
    "GuideStatementsIT.theListHasOnlyTheRunsOfAWorkerThatIsGone"
   ],
   "edits": [
    [
     "deploy/README.md",
     "       AND EXISTS (SELECT 1 FROM runworker.run_claim c WHERE c.run_id=r.run_id AND c.slot='execute')\n",
     ""
    ]
   ]
  },
  {
   "id": "6.27b-list-without-the-held-runs",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideStatementsIT",
   "expect": [
    "GuideStatementsIT.theListHasOnlyTheRunsOfAWorkerThatIsGone"
   ],
   "edits": [
    [
     "deploy/README.md",
     "EXISTS (SELECT 1 FROM orchestrator.run_worker_hold h JOIN orchestrator.run_worker w USING (worker_id)\n                      WHERE h.hold_id=r.run_id AND h.is_held AND w.host='<lost>')\n         OR ",
     ""
    ]
   ]
  },
  {
   "id": "6.27c-list-with-every-host",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideStatementsIT",
   "expect": [
    "GuideStatementsIT.theListHasOnlyTheRunsOfAWorkerThatIsGone"
   ],
   "edits": [
    [
     "deploy/README.md",
     "h.is_held AND w.host='<lost>'",
     "h.is_held"
    ]
   ]
  },
  {
   "id": "6.28-repair-of-every-host",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideStatementsIT",
   "expect": [
    "GuideStatementsIT.theRepairTakesOnlyTheBuildsOfTheLostHost"
   ],
   "edits": [
    [
     "deploy/README.md",
     "release_pending=false WHERE held_on='<lost>' AND stored_at IS NULL",
     "release_pending=false WHERE stored_at IS NULL"
    ]
   ]
  }
 ],
 "guide-3": [
  {
   "id": "6.29-new-name-without-the-schema",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideStatementsIT",
   "expect": [
    "GuideStatementsIT.aHostGetsItsNewName"
   ],
   "edits": [
    [
     "deploy/README.md",
     "UPDATE orchestrator.factory_run SET held_host='<new>'",
     "UPDATE factory_run SET held_host='<new>'"
    ]
   ]
  },
  {
   "id": "6.30-new-block-that-nobody-runs",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideStatementsIT",
   "expect": [
    "GuideStatementsIT.everyWritingBlockOfTheGuideIsRunHere"
   ],
   "edits": [
    [
     "deploy/README.md",
     "\n#### Back to one host\n",
     "\n#### Back to one host\n\n```sql\nUPDATE orchestrator.factory_run SET held_host=NULL WHERE false;\n```\n"
    ]
   ]
  },
  {
   "id": "6.31-hidden-items-without-the-search-path",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideStatementsIT",
   "expect": [
    "GuideStatementsIT.theHiddenItemsAreShownAgain"
   ],
   "edits": [
    [
     "docs/HISTORY.md",
     "SET search_path TO orchestrator; UPDATE work_item SET left_out",
     "UPDATE work_item SET left_out"
    ]
   ]
  },
  {
   "id": "764.18-repair-takes-a-build-that-has-a-host",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideStatementsIT",
   "expect": [
    "GuideStatementsIT.aBuildWithoutAHostIsListedAndGetsOne"
   ],
   "edits": [
    [
     "deploy/README.md",
     "UPDATE runworker.work_run SET held_on='<host>' WHERE run_id='<run_id>' AND held_on IS NULL;",
     "UPDATE runworker.work_run SET held_on='<host>' WHERE run_id='<run_id>';"
    ]
   ]
  },
  {
   "id": "764.25-dropped-build-is-listed",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideStatementsIT",
   "expect": [
    "GuideStatementsIT.aBuildWithoutAHostIsListedAndGetsOne"
   ],
   "edits": [
    [
     "deploy/README.md",
     "\n  AND (handoff_dropped_at IS NULL OR held_by <> 'DOCKER');",
     ";"
    ]
   ]
  }
 ]
};
