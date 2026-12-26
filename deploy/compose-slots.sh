#!/usr/bin/env bash
# Both Compose files must pass the two slot numbers, the partitions, the agent's limits and the name of the host to the run worker: the default of
# each when deploy/.env does not set it, and the operator's value when it does. Compose drops a variable no service names without a word, so a value in
# deploy/.env would otherwise change nothing. It renders the files and starts no container. Needs docker and jq.
#
#   ./deploy/compose-slots.sh
set -euo pipefail

DEPLOY="$(cd "$(dirname "$0")" && pwd)"
FAILED=0
ENV_FILE="$(mktemp)"
trap 'rm -f "$ENV_FILE"' EXIT
# A shell's own value would win over the env file.
unset SPIRE_RUN_REVIEW_CONCURRENCY SPIRE_RUN_BUILD_CONCURRENCY SPIRE_RUN_AGENT_MEMORY_MIB SPIRE_RUN_AGENT_CPU_MILLIS SPIRE_RUN_AGENT_MAX_TASKS \
    SPIRE_RUN_TOPIC_PARTITIONS SPIRE_RUN_HOST_ID

# The run worker's "<reviews>/<builds>/<memory MiB>/<CPU millicores>/<threads>/<partitions>/<host>" as Compose renders them.
slots() {   # slots <compose file>
    docker compose -f "$DEPLOY/$1" --env-file "$ENV_FILE" --profile factory config --format json \
        | jq -r '.services["run-worker"].environment | "\(.SPIRE_RUN_REVIEW_CONCURRENCY)/\(.SPIRE_RUN_BUILD_CONCURRENCY)/\(.SPIRE_RUN_AGENT_MEMORY_MIB)/\(.SPIRE_RUN_AGENT_CPU_MILLIS)/\(.SPIRE_RUN_AGENT_MAX_TASKS)/\(.SPIRE_RUN_TOPIC_PARTITIONS)/\(.SPIRE_RUN_HOST_ID)"'
}

expect() {   # expect <compose file> <what> <reviews>/<builds>/<memory>/<cpu>/<threads>/<partitions>/<host>
    local got
    got="$(slots "$1")" || got="no render"
    if [ "$got" = "$3" ]; then
        printf '  PASS  %s: %s is %s (reviews/builds/MiB/millicores/threads/partitions/host)\n' "$1" "$2" "$got"
    else
        printf '  FAIL  %s: %s is %s (reviews/builds/MiB/millicores/threads/partitions/host), expected %s\n' "$1" "$2" "$got" "$3"
        FAILED=1
    fi
}

for file in compose.yml compose.ghcr.yml; do
    cat "$DEPLOY/.env.example" > "$ENV_FILE"
    expect "$file" "the default" 2/1/4096/2000/512/1/
    printf '\nSPIRE_RUN_REVIEW_CONCURRENCY=3\nSPIRE_RUN_BUILD_CONCURRENCY=4\nSPIRE_RUN_AGENT_MEMORY_MIB=8192\nSPIRE_RUN_AGENT_CPU_MILLIS=4000\nSPIRE_RUN_AGENT_MAX_TASKS=2048\nSPIRE_RUN_TOPIC_PARTITIONS=6\nSPIRE_RUN_HOST_ID=TEST-host\n' >> "$ENV_FILE"
    expect "$file" "a value set in the env file" 3/4/8192/4000/2048/6/TEST-host
done
exit "$FAILED"
