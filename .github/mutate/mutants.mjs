export const G={
 "plain-guide": [
  {
   "id": "guide",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideStatementsIT --tests *.GuideLostHostIT --tests *.GuideHiddenItemsIT",
   "edits": []
  }
 ],
 "plain-arch": [
  {
   "id": "arch",
   "tests": ":spire-arch:test --rerun",
   "edits": []
  }
 ],
 "plain-script": [
  {
   "id": "script",
   "tests": "bash ./deploy/compose-worker.sh",
   "edits": []
  }
 ],
 "script-new": [
  {
   "id": "6.36-public-address-is-accepted",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "address \"0.0.0.0\" with",
    "address \"203.0.113.7\" with"
   ],
   "edits": [
    [
     "deploy/shared-address.sh",
     "is_private \"$address\" || refuse \"$address is not an address of a private network.\"\n",
     ""
    ]
   ]
  },
  {
   "id": "6.37a-anything-is-an-address",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "address \"localhost\" with",
    "address \"10.077.0.1\" with",
    "address \"10.77.0.1.\" with"
   ],
   "edits": [
    [
     "deploy/shared-address.sh",
     "is_ipv4 \"$address\" || refuse \"\\\"$address\\\" is not an IPv4 address.\"\n",
     ""
    ]
   ]
  },
  {
   "id": "6.37b-zero-in-front",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "address \"10.077.0.1\" with"
   ],
   "edits": [
    [
     "deploy/shared-address.sh",
     "'' | 0?* | ????*",
     "'' | ????*"
    ]
   ]
  },
  {
   "id": "6.37c-dot-at-the-end",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "address \"10.77.0.1.\" with"
   ],
   "edits": [
    [
     "deploy/shared-address.sh",
     "[ \"$#\" -eq 4 ] && [ \"$1.$2.$3.$4\" = \"$whole\" ] || return 1",
     "[ \"$#\" -eq 4 ] || return 1"
    ]
   ]
  },
  {
   "id": "6.38-other-address-than-the-file",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "expected \"A value of your shell wins\""
   ],
   "edits": [
    [
     "deploy/shared-address.sh",
     "[ \"$written\" = \"$address\" ] || refuse \"Compose uses $address, and deploy/.env has \\\"$written\\\". A value of your shell wins over the file: run \\\"unset SPIRE_SHARED_ADDRESS\\\".\"\n",
     ""
    ]
   ]
  },
  {
   "id": "6.39a-broker-does-not-wait",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "wait until the address is accepted"
   ],
   "edits": [
    [
     "deploy/compose.shared.yml",
     "  redpanda:\n    depends_on:\n      shared-address:\n        condition: service_completed_successfully\n",
     "  redpanda:\n"
    ]
   ]
  },
  {
   "id": "6.39b-database-does-not-wait",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "wait until the address is accepted"
   ],
   "edits": [
    [
     "deploy/compose.shared.yml",
     "  postgres:\n    depends_on:\n      shared-address:\n        condition: service_completed_successfully\n",
     "  postgres:\n"
    ]
   ]
  },
  {
   "id": "6.40-check-gets-a-fixed-address",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "the check gets the address on which compose.yml opens the ports",
    "the check gets the address on which compose.ghcr.yml opens the ports"
   ],
   "edits": [
    [
     "deploy/compose.shared.yml",
     "command: [\"${SPIRE_SHARED_ADDRESS:?set in .env}\", ",
     "command: [\"10.77.0.1\", "
    ]
   ]
  },
  {
   "id": "6.41-example-has-the-e2e-ports",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "on the ports of the packaged stack",
    "look for the issuer where Keycloak names itself"
   ],
   "edits": [
    [
     "deploy/.env.example",
     "\n#SPIRE_UI_PORT=34800\n#SPIRE_KEYCLOAK_PORT=34867\n",
     "\nSPIRE_UI_PORT=34800\nSPIRE_KEYCLOAK_PORT=34867\n"
    ]
   ]
  },
  {
   "id": "6.42-no-e2e-issuer",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "and its services look for the issuer there"
   ],
   "edits": [
    [
     "deploy/.env.example",
     "#SPIRE_OIDC_AUTH_SERVER_URL=http://host.docker.internal:34867/realms/spire\n",
     ""
    ]
   ]
  }
 ],
 "script-old": [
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
    ],
    [
     "deploy/compose.shared.yml",
     "command: [\"${SPIRE_SHARED_ADDRESS:?set in .env}\", ",
     "command: [\"${SPIRE_SHARED_ADDRESS:-0.0.0.0}\", "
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
 "helm": [
  {
   "id": "6.18-shared-file-relaxes-the-guard",
   "tests": "bash ./deploy/helm/spire/tests/render.sh",
   "expect": [
    "compose.shared.yml mentions"
   ],
   "count": 0,
   "edits": [
    [
     "deploy/compose.shared.yml",
     "\n  postgres:\n",
     "\n  # SPIRE_SECURITY_ALLOW_INSECURE_PROVIDER_URLS\n  postgres:\n"
    ]
   ]
  }
 ],
 "lost-1": [
  {
   "id": "6.25-end-without-the-search-path",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideLostHostIT",
   "expect": [
    "GuideLostHostIT.aRunOnTheListIsEndedOnce"
   ],
   "edits": [
    [
     "deploy/README.md",
     "     SET search_path TO orchestrator;\n",
     ""
    ]
   ]
  },
  {
   "id": "6.28-repair-of-every-host",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideLostHostIT",
   "expect": [
    "GuideLostHostIT.theRepairTakesOnlyTheBuildsOfTheLostHost"
   ],
   "edits": [
    [
     "deploy/README.md",
     "release_pending=false WHERE held_on='<lost>' AND stored_at IS NULL",
     "release_pending=false WHERE stored_at IS NULL"
    ]
   ]
  },
  {
   "id": "6.32-list-with-a-run-that-goes-on",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideLostHostIT",
   "expect": [
    "GuideLostHostIT.theListLeavesOutEachRunThatSomebodyHasOrWillTake"
   ],
   "edits": [
    [
     "deploy/README.md",
     "        AND NOT EXISTS (SELECT 1 FROM runworker.run_lease l\n                         WHERE l.run_id=r.run_id AND l.preserved_at IS NULL AND l.heartbeat_at >= now() - interval '10 minutes')\n",
     ""
    ]
   ]
  },
  {
   "id": "6.33-list-without-a-kept-run",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideLostHostIT",
   "expect": [
    "GuideLostHostIT.theListHasEachRunThatNobodyHasAnyMore"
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
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideLostHostIT",
   "expect": [
    "GuideLostHostIT.theRepairTakesOnlyTheBuildsOfTheLostHost"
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
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideLostHostIT",
   "expect": [
    "GuideLostHostIT.theRepairTakesOnlyTheBuildsOfTheLostHost"
   ],
   "edits": [
    [
     "deploy/README.md",
     "WHERE ran_on='<lost>' AND cleaned_at",
     "WHERE cleaned_at"
    ]
   ]
  }
 ],
 "lost-2": [
  {
   "id": "6.43-list-without-dispatch-uncertain",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideLostHostIT",
   "expect": [
    "GuideLostHostIT.theListHasEachRunThatNobodyHasAnyMore"
   ],
   "edits": [
    [
     "deploy/README.md",
     "('queued','running','dispatch_uncertain') AND c.claimed_at",
     "('queued','running') AND c.claimed_at"
    ]
   ]
  },
  {
   "id": "6.44-list-asks-for-the-host-again",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideLostHostIT",
   "expect": [
    "GuideLostHostIT.theListHasEachRunThatNobodyHasAnyMore"
   ],
   "edits": [
    [
     "deploy/README.md",
     "\n        AND NOT EXISTS (SELECT 1 FROM orchestrator.run_worker_hold h JOIN orchestrator.run_worker w USING (worker_id)\n                         WHERE h.hold_id=r.run_id AND h.is_held AND w.seen_at >= now() - interval '10 minutes');\n",
     "\n        AND NOT EXISTS (SELECT 1 FROM orchestrator.run_worker_hold h JOIN orchestrator.run_worker w USING (worker_id)\n                         WHERE h.hold_id=r.run_id AND h.is_held AND w.seen_at >= now() - interval '10 minutes')\n        AND (EXISTS (SELECT 1 FROM orchestrator.run_worker_hold h JOIN orchestrator.run_worker w USING (worker_id)\n                       WHERE h.hold_id=r.run_id AND h.is_held AND w.host='<lost>')\n          OR EXISTS (SELECT 1 FROM runworker.run_lease l WHERE l.run_id=r.run_id AND l.heartbeat_at < now() - interval '10 minutes'));\n"
    ]
   ]
  },
  {
   "id": "6.45-list-with-a-new-claim",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideLostHostIT",
   "expect": [
    "GuideLostHostIT.theListLeavesOutEachRunThatSomebodyHasOrWillTake"
   ],
   "edits": [
    [
     "deploy/README.md",
     " AND c.claimed_at < now() - interval '10 minutes'\n",
     "\n"
    ]
   ]
  },
  {
   "id": "6.46a-list-without-the-hold",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideLostHostIT",
   "expect": [
    "GuideLostHostIT.theListLeavesOutEachRunThatSomebodyHasOrWillTake"
   ],
   "edits": [
    [
     "deploy/README.md",
     "\n        AND NOT EXISTS (SELECT 1 FROM orchestrator.run_worker_hold h JOIN orchestrator.run_worker w USING (worker_id)\n                         WHERE h.hold_id=r.run_id AND h.is_held AND w.seen_at >= now() - interval '10 minutes');\n",
     ";\n"
    ]
   ]
  },
  {
   "id": "6.46b-hold-of-a-silent-worker",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideLostHostIT",
   "expect": [
    "GuideLostHostIT.theListHasEachRunThatNobodyHasAnyMore"
   ],
   "edits": [
    [
     "deploy/README.md",
     " AND w.seen_at >= now() - interval '10 minutes'",
     ""
    ]
   ]
  }
 ],
 "lost-3": [
  {
   "id": "6.47-end-asks-for-the-claim-only",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideLostHostIT",
   "expect": [
    "GuideLostHostIT.aRunThatIsNotOnTheListIsNotEnded",
    "GuideLostHostIT.nothingIsEndedWithoutTheList"
   ],
   "edits": [
    [
     "deploy/README.md",
     "EXISTS (SELECT 1 FROM dead_run d WHERE d.run_id=factory_run.run_id)",
     "EXISTS (SELECT 1 FROM runworker.run_claim c WHERE c.run_id=factory_run.run_id AND c.slot='execute')"
    ]
   ]
  },
  {
   "id": "6.48-end-without-dispatch-uncertain",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideLostHostIT",
   "expect": [
    "GuideLostHostIT.aRunOnTheListIsEndedOnce"
   ],
   "edits": [
    [
     "deploy/README.md",
     "('queued','running','dispatch_uncertain')\n         AND EXISTS",
     "('queued','running')\n         AND EXISTS"
    ]
   ]
  },
  {
   "id": "6.49-repair-of-a-living-host",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideLostHostIT",
   "expect": [
    "GuideLostHostIT.aHostThatWasAliveIsNotRepaired"
   ],
   "edits": [
    [
     "deploy/README.md",
     "   DO $$ BEGIN\n     IF EXISTS (SELECT 1 FROM runworker.run_host WHERE host='<lost>' AND seen_at > now() - interval '2 hours') THEN\n       RAISE EXCEPTION 'A run worker of this host was alive in the last two hours';\n     END IF;\n   END $$;\n",
     ""
    ]
   ]
  },
  {
   "id": "6.50-guests-of-every-host",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideLostHostIT",
   "expect": [
    "GuideLostHostIT.theWayBackAsksForTheGuestsOfThatHostOnly"
   ],
   "edits": [
    [
     "deploy/README.md",
     " WHERE host='<second>'",
     ""
    ]
   ]
  }
 ],
 "names-hidden": [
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
    "GuideStatementsIT.everyWritingBlockOfTheGuideIsRunHereOrInGuideLostHostIT"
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
  },
  {
   "id": "6.31-hidden-items-without-the-search-path",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideHiddenItemsIT",
   "expect": [
    "GuideHiddenItemsIT.theHiddenItemsAreShownAgain"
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
   "id": "6.51-no-item-is-shown-again",
   "tests": ":spire-orchestrator:test --rerun --tests *.GuideHiddenItemsIT",
   "expect": [
    "GuideHiddenItemsIT.theHiddenItemsAreShownAgain"
   ],
   "edits": [
    [
     "docs/HISTORY.md",
     "UPDATE work_item SET left_out = false WHERE left_out;",
     "UPDATE work_item SET left_out = false WHERE false;"
    ]
   ]
  }
 ]
};
