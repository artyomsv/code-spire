#!/usr/bin/env bash
# The two files of a second Docker host (deploy/README.md, "A second Docker host") against the files that they go with:
#
#   compose.worker.yml   has every variable of the run worker in compose.ghcr.yml, passes it on in the same way, and names the
#                        ports that compose.shared.yml opens
#   compose.shared.yml   opens two ports on one address, and changes nothing else of the broker. Before that, shared-address.sh
#                        must accept the address
#
# and an installation without them opens neither port. The firewall rules of the guide name the bridge and the ports of these
# files. It renders the files and runs shared-address.sh here; it starts no container. Needs docker and jq.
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
ISSUER='"\(.services.keycloak.environment.KC_HOSTNAME)/realms/spire" as $keycloak
    | [.services[] | .environment.SPIRE_OIDC_AUTH_SERVER_URL? // empty] | unique | if . == [$keycloak] then "the same" else "\($keycloak) and \(.)" end'
# The three lines that an e2e run takes the "#" away from.
sed -E 's/^#(SPIRE_(UI_PORT|KEYCLOAK_PORT|OIDC_AUTH_SERVER_URL)=)/\1/' "$WORK/default.env" > "$WORK/e2e.env"
for file in compose.yml compose.ghcr.yml; do
    render "$WORK/default.env" "$file" > "$WORK/plain.json"
    render "$WORK/default.env" "$file" compose.shared.yml > "$WORK/shared.json"
    same "$file alone opens the dashboard and Keycloak only, on the ports of the packaged stack" \
        "$(printf 'keycloak every address:34767 -> 8080\nui every address:34700 -> 8080')" "$(jq -r "$PUBLISHED" "$WORK/plain.json" | sort)"
    same "the services of $file look for the issuer where Keycloak names itself" "the same" "$(jq -r "$ISSUER" "$WORK/plain.json")"
    render "$WORK/e2e.env" "$file" > "$WORK/e2e.json"
    same "$file with the e2e lines of the example moves both ports" \
        "$(printf 'keycloak every address:34867 -> 8080\nui every address:34800 -> 8080')" "$(jq -r "$PUBLISHED" "$WORK/e2e.json" | sort)"
    same "and its services look for the issuer there" "the same" "$(jq -r "$ISSUER" "$WORK/e2e.json")"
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
    same "the broker and the database of $file wait until the address is accepted" "service_completed_successfully service_completed_successfully" \
        "$(jq -r '[.services.redpanda, .services.postgres] | map(.depends_on["shared-address"].condition) | join(" ")' "$WORK/shared.json")"
    # A value of the shell wins over the file. The check must get that one, and not the one in the file.
    SPIRE_SHARED_ADDRESS=192.168.7.7 render "$WORK/default.env" "$file" compose.shared.yml > "$WORK/exported.json"
    same "the check gets the address on which $file opens the ports" "192.168.7.7 192.168.7.7 192.168.7.7" \
        "$(jq -r '[.services["shared-address"].command[0], .services.redpanda.ports[0].host_ip, .services.postgres.ports[0].host_ip] | join(" ")' "$WORK/exported.json")"
    same "the check of $file runs shared-address.sh with deploy/.env" "sh /shared-address.sh /deploy.env .env:/deploy.env shared-address.sh:/shared-address.sh" \
        "$(jq -r '.services["shared-address"] | (.entrypoint + .command[1:] + ([.volumes[] | "\(.source | split("[/\\\\]"; "") | last):\(.target)"] | sort)) | join(" ")' "$WORK/shared.json")"
    refuses SPIRE_SHARED_ADDRESS "$file" compose.shared.yml
    refuses SPIRE_RUN_TOPIC_PARTITIONS "$file" compose.shared.yml
done

# A Docker service with userns-remap gives the container another user, which cannot read a deploy/.env of mode 0600.
same "the check can read a private deploy/.env, has no network and changes no file" "host none true true" \
    "$(jq -r '.services["shared-address"] | [.userns_mode, .network_mode, .volumes[].read_only] | join(" ")' "$WORK/shared.json")"

# --- What shared-address.sh accepts ---
address() {   # address <expected text> <the address that Compose uses> <a line of the env file>...
    local expected="$1" used="$2" said
    shift 2
    printf '%s\n' "$@" > "$WORK/address.env"
    if said="$(sh "$DEPLOY/shared-address.sh" "$used" "$WORK/address.env" 2>&1)"; then said="accepted: $said"; else said="refused: $said"; fi
    case "$said" in
        *"$expected"*) pass "address \"$used\" with \"$1\": $expected" ;;
        *) fail "address \"$used\" with \"$1\": expected \"$expected\", got: $said" ;;
    esac
}
for good in 10.77.0.1 192.168.1.20 172.16.0.1 172.31.255.254 100.64.0.1 100.127.255.254; do
    address "accepted: OK" "$good" "SPIRE_SHARED_ADDRESS=$good"
done
for public in 0.0.0.0 127.0.0.1 203.0.113.7 172.15.0.1 172.32.0.1 100.63.0.1 100.128.0.1 192.169.0.1; do
    address "is not an address of a private network" "$public" "SPIRE_SHARED_ADDRESS=$public"
done
for other in "" " " ::1 fd00::1 "[::]" localhost 10.77.0 10.77.0.1. 10..0.1 10.77.0.1.2 10.77.0.256 10.077.0.1 10.77.0.1/24 "10.77.0.1 "; do
    address "is not an IPv4 address" "$other" "SPIRE_SHARED_ADDRESS=$other"
done
address "A value of your shell wins" 192.168.7.7 SPIRE_SHARED_ADDRESS=10.77.0.1
address "A value of your shell wins" 10.77.0.1 "#SPIRE_SHARED_ADDRESS=10.77.0.1"
address "A value of your shell wins" 10.77.0.1 SPIRE_SHARED_ADDRESS=10.77.0.1 SPIRE_SHARED_ADDRESS=10.77.0.9
address "accepted: OK" 10.77.0.1 SPIRE_SHARED_ADDRESS=10.77.0.9 'SPIRE_SHARED_ADDRESS="10.77.0.1"  # the first host'

# --- What shared-address.sh never prints ---
hides() {   # hides <what> <the address that Compose uses> <the value in the env file>: TEST-SECRET must not be in the output
    local said
    printf 'SPIRE_SHARED_ADDRESS=%s\n' "$3" > "$WORK/address.env"
    if said="$(sh "$DEPLOY/shared-address.sh" "$2" "$WORK/address.env" 2>&1)"; then fail "$1: it was accepted"; return; fi
    case "$said" in
        *TEST-SECRET*) fail "$1: the value is in the output" ;;
        *"REFUSED: "*) pass "$1: refused, and the value is not in the output" ;;
        *) fail "$1: refused without a reason" ;;
    esac
}
hides "a word as the address" TEST-SECRET 10.77.0.1
hides "a word in deploy/.env" 10.77.0.1 TEST-SECRET
hides "a word in both" TEST-SECRET TEST-SECRET

for name in SPIRE_SHARED_ADDRESS SPIRE_RUN_TOPIC_PARTITIONS SPIRE_VERSION POSTGRES_DB POSTGRES_USER POSTGRES_PASSWORD \
    SPIRE_ENCRYPTION_KEYSET SPIRE_OIDC_AUTH_SERVER_URL SPIRE_OIDC_RUN_WORKER_SECRET SPIRE_TRUSTED_PROXIES; do
    refuses "$name" compose.worker.yml
done
exit "$FAILED"
