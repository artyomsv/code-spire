#!/usr/bin/env bash
# Checks the rendered manifests against their schemas. The schemas come from the internet: they are kept in ~/.cache/kubeconform, and a
# failed download ("Errors" in the summary) is tried again, three times in all. A wrong manifest ("Invalid") fails at once
# (artyomsv/code-spire#788). Needs kubeconform; --self-test needs only bash.
#
#   ./deploy/check-schemas.sh [--self-test]
set -euo pipefail

cd "$(dirname "$0")/.."
CACHE="${HOME}/.cache/kubeconform"
PAUSE=15

conform() {
    kubeconform -strict -summary -cache "$CACHE" \
        -schema-location default \
        -schema-location 'https://raw.githubusercontent.com/datreeio/CRDs-catalog/main/{{.Group}}/{{.ResourceKind}}_{{.ResourceAPIVersion}}.json' \
        deploy/k8s/simple/spire.yaml deploy/k8s/production/spire.yaml \
        deploy/examples/cloudnative-pg/cluster.yaml
}

check() {
    local try summary
    for try in 1 2 3; do
        if summary="$(conform)"; then printf '%s\n' "$summary"; return 0; fi
        printf '%s\n' "$summary"
        grep -qE 'Invalid: 0, Errors: [1-9]' <<<"$summary" || return 1
        [ "$try" -lt 3 ] || return 1
        echo "try $try: a schema could not be read"
        sleep $((try * PAUSE))
    done
}

# expect <what> <exit> <calls> <"exit|summary" of each call...>
expect() {
    local what="$1" exit="$2" calls="$3" got=0 made
    shift 3
    printf '%s\n' "$@" > "$PLAN"
    : > "$CALLS"
    check > /dev/null || got=$?
    made="$(wc -l < "$CALLS" | tr -d ' ')"
    if [ "$got/$made" = "$exit/$calls" ]; then echo "  PASS  $what"; else echo "  FAIL  $what: exit/calls $got/$made, expected $exit/$calls"; FAILED=1; fi
}

self_test() {
    FAILED=0 PAUSE=0 PLAN="$(mktemp)" CALLS="$(mktemp)"
    conform() {
        echo call >> "$CALLS"
        local line
        line="$(sed -n "$(wc -l < "$CALLS" | tr -d ' ')p" "$PLAN")"
        echo "${line#*|}"
        return "${line%%|*}"
    }
    local ok='0|Valid: 2, Invalid: 0, Errors: 0, Skipped: 0' lost='1|Valid: 1, Invalid: 0, Errors: 1, Skipped: 0'
    expect 'good manifests need one call' 0 1 "$ok"
    expect 'a failed download is tried again' 0 2 "$lost" "$ok"
    expect 'three failed downloads fail' 1 3 "$lost" "$lost" "$lost"
    expect 'a wrong manifest fails at once' 1 1 '1|Valid: 1, Invalid: 1, Errors: 0, Skipped: 0' "$ok"
    expect 'a wrong manifest beside a failed download fails at once' 1 1 '1|Valid: 0, Invalid: 1, Errors: 1, Skipped: 0' "$ok"
    expect 'no summary fails at once' 1 1 '1|' "$ok"
    rm -f "$PLAN" "$CALLS"
    return "$FAILED"
}

if [ "${1:-}" = "--self-test" ]; then self_test; else mkdir -p "$CACHE"; check; fi
