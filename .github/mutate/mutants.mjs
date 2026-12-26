export const G={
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
     "is_ipv4 \"$address\" || refuse \"the value of SPIRE_SHARED_ADDRESS is not an IPv4 address.\"\n",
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
     "[ \"$written\" = \"$address\" ] || refuse \"Compose uses $address, and deploy/.env has $written. A value of your shell wins over the file: run \\\"unset SPIRE_SHARED_ADDRESS\\\".\"\n",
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
  },
  {
   "id": "6.52-wrong-address-is-printed",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "a word as the address: the value is in the output",
    "a word in both: the value is in the output"
   ],
   "edits": [
    [
     "deploy/shared-address.sh",
     "is_ipv4 \"$address\" || refuse \"the value of SPIRE_SHARED_ADDRESS is not an IPv4 address.\"\n",
     "is_ipv4 \"$address\" || refuse \"\\\"$address\\\" is not an IPv4 address.\"\n"
    ]
   ]
  },
  {
   "id": "6.53-word-of-the-file-is-printed",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "a word in deploy/.env: the value is in the output"
   ],
   "edits": [
    [
     "deploy/shared-address.sh",
     "is_ipv4 \"$written\" || written=\"no IPv4 address for it\"\n",
     ""
    ]
   ]
  },
  {
   "id": "6.54-user-of-userns-remap",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "the check can read a private deploy/.env, has no network and changes no file"
   ],
   "edits": [
    [
     "deploy/compose.shared.yml",
     "    userns_mode: host\n",
     ""
    ]
   ]
  },
  {
   "id": "6.55a-check-has-a-network",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "the check can read a private deploy/.env, has no network and changes no file"
   ],
   "edits": [
    [
     "deploy/compose.shared.yml",
     "    network_mode: none\n",
     ""
    ]
   ]
  },
  {
   "id": "6.55b-script-can-be-written",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "the check can read a private deploy/.env, has no network and changes no file"
   ],
   "edits": [
    [
     "deploy/compose.shared.yml",
     "        target: /shared-address.sh\n        read_only: true\n",
     "        target: /shared-address.sh\n"
    ]
   ]
  },
  {
   "id": "6.55c-env-file-can-be-written",
   "tests": "bash ./deploy/compose-worker.sh",
   "expect": [
    "the check can read a private deploy/.env, has no network and changes no file"
   ],
   "edits": [
    [
     "deploy/compose.shared.yml",
     "        target: /deploy.env\n        read_only: true\n",
     "        target: /deploy.env\n"
    ]
   ]
  }
 ]
};
