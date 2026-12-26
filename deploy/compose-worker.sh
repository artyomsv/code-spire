#!/usr/bin/env bash
# The two files of a second Docker host (deploy/README.md, "A second Docker host") against the files that they go with:
#
#   compose.worker.yml   has every variable of the run worker in compose.ghcr.yml, passes it on in the same way, and names the
#                        ports that compose.shared.yml opens
#   compose.shared.yml   opens two ports on one address, and changes nothing else of the broker
#
# and an installation without them opens neither port. The firewall rules of the guide name the bridge and the ports of these
# files. It renders the files and starts no container. Needs docker and jq.
#
#   ./deploy/compose-worker.sh
set -euo pipefail

DEPLOY="$(cd "$(dirname "$0")" && pwd)"
ADDRESS=192.0.2.10   # An address for documentation: no host has it.
FAILED=0
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
# A shell's own value would win over the env file.
for name in $(compgen -e | grep -E '^(SPIRE|POSTGRES|GATEWAY|KEYCLOAK|COMPOSE)_' || true); do unset "$name"; done

jq() { command jq "$@" | tr -d '\r'; }   # jq on Windows ends its lines with CR LF.
pass() { printf '  PASS  %s\n' "$1"; }
fail() { printf '  FAIL  %s\n' "$1"; FAILED=1; }

same() {   # same <what> <expected> <got>
    if [ -n "$2" ] && [ "$2" = "$3" ]; then
        pass "$1"
    else
        fail "$1"
        diff <(printf '%s\n' "$2") <(printf '%s\n' "$3") | sed 's/^/          /' || true
    fi
}

render() {   # render <env file> <compose file>...
    local env_file="$1" file
    shift
    local files=()
    for file in "$@"; do files+=(-f "$DEPLOY/$file"); done
    docker compose "${files[@]}" --env-file "$env_file" --profile factory config --format json
}

refuses() {   # refuses <variable> <compose file>...: an empty value must stop Compose, by the name of the variable
    local name="$1" said
    shift
    { cat "$WORK/default.env"; printf '%s=\n' "$name"; } > "$WORK/without.env"
    if said="$(render "$WORK/without.env" "$@" 2>&1 >/dev/null)"; then
        fail "$* starts without $name"
    elif grep -q "$name" <<< "$said"; then
        pass "$* does not start without $name"
    else
        fail "$* without $name fails for another reason: $said"
    fi
}

# --- Two env files: what the example gives, and a value of its own for each variable that a run worker reads ---
{ cat "$DEPLOY/.env.example"; printf '\nSPIRE_SHARED_ADDRESS=%s\nSPIRE_RUN_TOPIC_PARTITIONS=2\nSPIRE_VERSION=TEST-version\n' "$ADDRESS"; } > "$WORK/default.env"
{
    cat "$WORK/default.env"
    { sed -n '/^  run-worker:/,/^  ui:/p' "$DEPLOY/compose.ghcr.yml"; cat "$DEPLOY/compose.worker.yml"; } \
        | grep -v '^ *#' | grep -oE '\$\{[A-Z_]+' | tr -d '${' | sort -u | sed 's/.*/&=TEST-&/'
    # These two are not free text for Compose.
    printf 'SPIRE_SHARED_ADDRESS=%s\nSPIRE_RUN_DOCKER_SOCKET=/TEST/docker.sock\n' "$ADDRESS"
} > "$WORK/each.env"

# --- The run worker of the second host ---
# Only its way to the database and to the broker is another one.
ELSEWHERE='del(.QUARKUS_DATASOURCE_JDBC_URL, .KAFKA_BOOTSTRAP_SERVERS)'
for env in default each; do
    render "$WORK/$env.env" compose.ghcr.yml > "$WORK/first.json"
    render "$WORK/$env.env" compose.worker.yml > "$WORK/second.json"
    same "compose.worker.yml has the variables of compose.ghcr.yml ($env.env)" \
        "$(jq -r '.services["run-worker"].environment | keys[]' "$WORK/first.json")" \
        "$(jq -r '.services["run-worker"].environment | keys[]' "$WORK/second.json")"
    same "compose.worker.yml gives them the same values ($env.env)" \
        "$(jq -S ".services[\"run-worker\"].environment | $ELSEWHERE" "$WORK/first.json")" \
        "$(jq -S ".services[\"run-worker\"].environment | $ELSEWHERE" "$WORK/second.json")"
    for part in image volumes stop_grace_period restart; do
        same "compose.worker.yml has the same $part ($env.env)" \
            "$(jq -S ".services[\"run-worker\"].$part" "$WORK/first.json")" \
            "$(jq -S ".services[\"run-worker\"].$part" "$WORK/second.json")"
    done
done

render "$WORK/default.env" compose.worker.yml > "$WORK/second.json"
same "compose.worker.yml has the run worker only" run-worker "$(jq -r '.services | keys[]' "$WORK/second.json")"
same "the run worker of the second host waits for no service of its own host" null \
    "$(jq -c '.services["run-worker"].depends_on' "$WORK/second.json")"
same "it opens no port" null "$(jq -c '.services["run-worker"].ports' "$WORK/second.json")"
same "its database is the first host" "jdbc:postgresql://$ADDRESS:34732/spire" \
    "$(jq -r '.services["run-worker"].environment.QUARKUS_DATASOURCE_JDBC_URL' "$WORK/second.json")"
same "its broker is the first host" "$ADDRESS:34792" \
    "$(jq -r '.services["run-worker"].environment.KAFKA_BOOTSTRAP_SERVERS' "$WORK/second.json")"
# Compose writes the pair with = or with :, by its version.
same "the name of the bundled Keycloak leads to the first host" "host.docker.internal $ADDRESS" \
    "$(jq -r '.services["run-worker"].extra_hosts[]' "$WORK/second.json" | sed 's/[=:]/ /')"

# --- The firewall rules of the guide: without them the containers of the runs reach the broker ---
rules() {   # rules <PreUp or PostDown> <-I or -D> <interface>: how many lines of the guide are this rule
    tr -d '\r' < "$DEPLOY/README.md" | sed 's/^ *//' | grep -cxF -- \
        "$1 = iptables -t raw $2 PREROUTING ! -i $3 -d 10.77.0.1 -p tcp -m multiport --dports 34792,34732 -j DROP" || true
}
unit_rules() {   # unit_rules <ExecStart or ExecStop> <-I or -D>: how many lines of the unit are this rule
    tr -d '\r' < "$DEPLOY/README.md" | grep -cxF -- \
        "$1=/usr/sbin/iptables -t raw $2 PREROUTING ! -i <allowed> -d 10.77.0.1 -p tcp -m multiport --dports 34792,34732 -j DROP" || true
}
BRIDGE="$(jq -r '.networks.default.driver_opts["com.docker.network.bridge.name"]' "$WORK/second.json")"
same "the run worker of the second host has the bridge spire-worker" spire-worker "$BRIDGE"
for interface in %i "$BRIDGE"; do
    same "the guide sets and removes the rule for $interface" "1 1" "$(rules PreUp -I "$interface") $(rules PostDown -D "$interface")"
done
# The same rule once more, in the systemd unit for a private network that exists already.
same "the unit of the guide sets and removes the rule" "1 1" "$(unit_rules ExecStart -I) $(unit_rules ExecStop -D)"

# The container itself must say OPEN or closed: a word of the shell around it would come also when no container ran.
same "the check of the guide gets its answer from the container, and has a port that must be open" 1 \
    "$(tr -d '\r' < "$DEPLOY/README.md" | sed 's/^ *//' | grep -cxF -- \
        "sudo docker run --rm alpine sh -c 'for port in 34767 34792 34732; do if nc -zw3 10.77.0.1 \$port; then echo \"\$port OPEN\"; else echo \"\$port closed\"; fi; done'" || true)"

# --- The first host, with either stack ---
PUBLISHED='.services | to_entries[] | .key as $service | .value.ports[]? | "\($service) \(.host_ip // "every address"):\(.published) -> \(.target)"'
LISTENERS='.services.redpanda.command[] | select(test("^--(advertise-)?kafka-addr="))'
for file in compose.yml compose.ghcr.yml; do
    render "$WORK/default.env" "$file" > "$WORK/plain.json"
    render "$WORK/default.env" "$file" compose.shared.yml > "$WORK/shared.json"
    same "$file alone opens the dashboard and Keycloak only" "keycloak ui" \
        "$(jq -r '.services | to_entries[] | select(.value.ports != null) | .key' "$WORK/plain.json" | sort | xargs)"
    same "$file with compose.shared.yml opens two more ports, on one address" \
        "$({ jq -r "$PUBLISHED" "$WORK/plain.json"; echo "postgres $ADDRESS:34732 -> 5432"; echo "redpanda $ADDRESS:34792 -> 19092"; } | sort)" \
        "$(jq -r "$PUBLISHED" "$WORK/shared.json" | sort)"
    same "compose.shared.yml changes only the listeners of the broker of $file" \
        "$(jq -r ".services.redpanda.command[] | select(test(\"kafka-addr=\") | not)" "$WORK/plain.json")" \
        "$(jq -r ".services.redpanda.command[] | select(test(\"kafka-addr=\") | not)" "$WORK/shared.json")"
    same "compose.shared.yml keeps the listener of $file and adds one" \
        "$(jq -r "$LISTENERS" "$WORK/plain.json" | sed -e 's|^--kafka-addr=.*|&,SHARED://0.0.0.0:19092|' \
            -e "s|^--advertise-kafka-addr=.*|&,SHARED://$ADDRESS:34792|")" \
        "$(jq -r "$LISTENERS" "$WORK/shared.json")"
    refuses SPIRE_SHARED_ADDRESS "$file" compose.shared.yml
    refuses SPIRE_RUN_TOPIC_PARTITIONS "$file" compose.shared.yml
done

for name in SPIRE_SHARED_ADDRESS SPIRE_RUN_TOPIC_PARTITIONS SPIRE_VERSION POSTGRES_DB POSTGRES_USER POSTGRES_PASSWORD \
    SPIRE_ENCRYPTION_KEYSET SPIRE_OIDC_AUTH_SERVER_URL SPIRE_OIDC_RUN_WORKER_SECRET SPIRE_TRUSTED_PROXIES; do
    refuses "$name" compose.worker.yml
done
exit "$FAILED"
