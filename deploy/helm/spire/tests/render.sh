#!/usr/bin/env bash
# Invariants that exist ONLY as configuration shape, which is why no unit test reaches them:
# flattening any of them would fail nothing and break everything.
#
# The checks span TWO sources, and each says which:
#   - rendered Helm output, for what the chart decides;
#   - in-repo config files, for what is baked into an image (the nginx template, the cookie paths).
# Treating the second group as manifest greps would make them vacuous — there is no cookie path in a
# manifest to find.
#
#   ./tests/render.sh              assert the invariants hold
#   ./tests/render.sh --self-test  assert each check catches its own break
set -uo pipefail

CHART="$(cd "$(dirname "$0")/.." && pwd)"
REPO="$(cd "$CHART/../../.." && pwd)"
NGINX="$REPO/spire-ui/nginx/default.conf.template"
FAILED=0

pass() { printf '  PASS  %s\n' "$1"; }
fail() { printf '  FAIL  %s\n' "$1"; FAILED=1; }

# `grep -q` with the input read to the end. Under pipefail, `printf "$render" | grep -q x` can read as
# "no match": grep -q exits at the first match, the writer of a large render gets SIGPIPE, and the
# pipeline's status is the writer's (seen once: "name: seal-canary missing from spire-run-worker").
# Every piped match in this file goes through here; never pipe into `grep -q`.
matches() { grep "$@" >/dev/null; }

# render <values-file> [extra helm args...]
# RENDER_CHART renders a copy of the chart instead (the appVersion check edits one); values still come
# from the real chart.
render() {
    local values="$1"; shift
    helm template spire "${RENDER_CHART:-$CHART}" -f "$CHART/$values" \
        --set secrets.existingSecret=TEST-spire-secrets \
        --set secrets.gatewayExistingSecret=TEST-spire-gateway-secrets \
        --set trustedProxies=10.244.0.0/16 \
        --set postgres.host=postgres.example.invalid \
        --set kafka.bootstrapServers=kafka.example.invalid:9092 \
        --set oidc.authServerUrl=https://idp.example.invalid/realms/spire \
        "$@" 2>&1
}

# The env block of one Deployment, as text. Splits the stream on document boundaries and keeps the one
# whose metadata names the wanted Deployment.
deployment() {   # deployment <rendered> <name>
    printf '%s' "$1" | awk -v want="$2" '
        BEGIN { RS = "\n---\n" }
        $0 ~ ("kind: Deployment") && $0 ~ ("name: " want "\n") { print }
    '
}

present() {   # present <rendered> <deployment> <needle>
    if deployment "$1" "$2" | matches -- "$3"; then pass "$3 present on $2"; else fail "$3 missing from $2"; fi
}

absent() {    # absent <rendered> <deployment> <needle>
    if deployment "$1" "$2" | matches -- "$3"; then fail "$3 must NOT reach $2"; else pass "$3 absent from $2"; fi
}

# One rendered object of any kind, by its metadata name (indented two spaces, so a container or port
# called the same does not match).
object() {   # object <rendered> <kind> <name>
    printf '%s' "$1" | awk -v kind="$2" -v want="$3" '
        BEGIN { RS = "\n---\n" }
        $0 ~ ("\nkind: " kind "\n") && $0 ~ ("\n  name: " want "\n") { print }
    '
}

# The Secret and key an env entry of a Deployment reads, as "<secret>/<key>".
secret_ref() {   # secret_ref <rendered> <deployment> <env name>
    deployment "$1" "$2" | grep -A4 -- "- name: $3\$" \
        | awk '/secretKeyRef:/ { f = 1 } f && /^ *name:/ { n = $2 } f && /^ *key:/ { k = $2 } END { print n "/" k }'
}

expect_ref() {   # expect_ref <rendered> <deployment> <env name> <secret/key>
    local got; got="$(secret_ref "$1" "$2" "$3")"
    if [ "$got" = "$4" ]; then pass "$2 reads $3 from $4"; else fail "$2 reads $3 from '$got', expected $4"; fi
}

# The names of the Services whose type reaches outside the cluster.
external_services() {   # external_services <rendered>
    printf '%s' "$1" | awk '
        BEGIN { RS = "\n---\n" }
        {
            n = split($0, l, "\n"); svc = 0; ext = 0; name = ""
            for (i = 1; i <= n; i++) {
                if (l[i] == "kind: Service") svc = 1
                if (name == "" && l[i] ~ /^  name: /) name = substr(l[i], 9)
                if (l[i] ~ /^  type: (NodePort|LoadBalancer)$/) ext = 1
            }
            if (svc && ext) print name
        }
    '
}

# 5 — the dashboard is the only Service that may leave the cluster. trusted-proxies means nothing if a
# service port is reachable directly, because anything that reaches it can forge X-Forwarded-For.
# ui.service.type makes spire-ui external through values; nothing may make another Service external.
only_ui_external() {   # only_ui_external <rendered> <label>
    local others
    others="$(external_services "$1" | grep -vx 'spire-ui' | tr '\n' ' ')"
    if [ -z "$others" ]; then
        pass "no Service but spire-ui is externally typed ($2)"
    else
        fail "externally typed Services other than spire-ui ($2): $others"
    fi
}

check_manifests() {
    local out
    out="$(render values-simple.yaml)"
    if printf '%s' "$out" | matches '^Error'; then
        fail "helm template failed: $(printf '%s' "$out" | head -3)"
        return
    fi

    # 1 + 2 — the two keysets never meet. A compromised internet-facing gateway must be able to verify
    # webhook signatures and nothing else (ADR-015).
    present "$out" spire-orchestrator SPIRE_ENCRYPTION_KEYSET
    present "$out" spire-worker       SPIRE_ENCRYPTION_KEYSET
    absent  "$out" spire-gateway      SPIRE_ENCRYPTION_KEYSET
    present "$out" spire-gateway      SPIRE_ENCRYPTION_WEBHOOK_KEYSET
    absent  "$out" spire-orchestrator SPIRE_ENCRYPTION_WEBHOOK_KEYSET
    absent  "$out" spire-worker       SPIRE_ENCRYPTION_WEBHOOK_KEYSET

    # 3 — the gateway connects as its own schema-scoped role.
    local gw orch
    gw="$(deployment "$out" spire-gateway | grep -A6 'name: QUARKUS_DATASOURCE_USERNAME' | grep -o 'key: [A-Z_]*' | head -1)"
    orch="$(deployment "$out" spire-orchestrator | grep -A6 'name: QUARKUS_DATASOURCE_USERNAME' | grep -o 'key: [A-Z_]*' | head -1)"
    if [ -n "$gw" ] && [ -n "$orch" ] && [ "$gw" != "$orch" ]; then
        pass "gateway datasource user differs from the orchestrator's ($gw vs $orch)"
    else
        fail "gateway and orchestrator resolve the same datasource user ('$gw' vs '$orch')"
    fi

    # 4 — three distinct OIDC client-secret keys. One shared secret ends the per-service isolation
    # without failing anything visible.
    local keys
    keys="$(printf '%s' "$out" | grep -A6 'name: SPIRE_OIDC_CLIENT_SECRET' | grep -o 'key: [A-Z_]*' | sort -u | wc -l)"
    if [ "$keys" -eq 3 ]; then
        pass "three distinct OIDC client-secret keys"
    else
        fail "expected 3 distinct OIDC client-secret keys, found $keys"
    fi

    # 5 — see only_ui_external. Here on the default render; check_any_cluster repeats it with the
    # dashboard made external.
    only_ui_external "$out" "default render"

    # 8 — the no-defaults contract: the chart must REFUSE to render without its required values, and
    # say which one is missing.
    #
    # This is its own assertion because `helm lint` does not enforce it. Lint reports every missing
    # required value as a WARNING and exits 0 — measured, not assumed — so a lint-only gate would pass
    # a chart that cannot install and would let a secret quietly acquire a default later.
    local bare rc
    bare="$(helm template spire "$CHART" -f "$CHART/values-simple.yaml" 2>&1)"
    rc=$?
    if [ "$rc" -ne 0 ] && printf '%s' "$bare" | matches 'is required'; then
        pass "the chart refuses to render without its required values"
    else
        fail "the chart rendered with NO secret names or trusted proxies (exit $rc) — something has a default"
    fi
}

# The values that let the chart install on any cluster (docs/superpowers/specs/2026-11-15-k8s-any-
# cluster-design.md): ui.service, extraEnv/extraEnvFrom, the password references, the storage classes,
# image.tag, and the CloudNativePG example. The defaults must render today's shape, so each value is
# checked both unset and set. The refusals are in self_test, because each is proven by a render that
# must FAIL.
check_any_cluster() {
    local out svc

    # 9 — the defaults render today's dashboard Service and today's password references.
    out="$(render values-simple.yaml)"
    svc="$(object "$out" Service spire-ui)"
    if printf '%s\n' "$svc" | matches -x '  type: ClusterIP'; then
        pass "spire-ui Service is ClusterIP by default"
    else
        fail "spire-ui Service is not ClusterIP by default: $(printf '%s\n' "$svc" | grep 'type:')"
    fi
    if printf '%s' "$out" | matches 'loadBalancerSourceRanges'; then
        fail "the default render has loadBalancerSourceRanges"
    else
        pass "the default render has no loadBalancerSourceRanges"
    fi
    if printf '%s' "$out" | matches 'storageClassName'; then
        fail "the default render names a storage class; empty must mean the cluster default"
    else
        pass "the default render names no storage class"
    fi
    expect_ref "$out" spire-orchestrator QUARKUS_DATASOURCE_PASSWORD TEST-spire-secrets/POSTGRES_PASSWORD
    expect_ref "$out" spire-worker       QUARKUS_DATASOURCE_PASSWORD TEST-spire-secrets/POSTGRES_PASSWORD
    expect_ref "$out" spire-gateway      QUARKUS_DATASOURCE_PASSWORD TEST-spire-gateway-secrets/GATEWAY_POSTGRES_PASSWORD

    # 10 — an empty image.tag is the chart's appVersion. Rendered from a copy whose appVersion is a
    # TEST- value, because the repository's appVersion is `edge`: a template that hard-coded `edge`
    # would pass a check against the real chart.
    local copy n
    copy="$(mktemp -d)"
    cp -R "$CHART" "$copy/spire"
    sed -i.bak 's/^appVersion:.*/appVersion: "TEST-appversion"/' "$copy/spire/Chart.yaml"
    out="$(RENDER_CHART="$copy/spire" render values-simple.yaml)"
    n="$(printf '%s' "$out" | grep -c 'image: "ghcr.io/artyomsv/spire-[a-z-]*:TEST-appversion"')"
    if [ "$n" -eq 4 ]; then
        pass "an empty image.tag pulls the chart's appVersion (4 images)"
    else
        fail "an empty image.tag should pull the appVersion on all 4 images, found $n"
    fi
    out="$(RENDER_CHART="$copy/spire" render values-simple.yaml --set image.tag=TEST-tag)"
    n="$(printf '%s' "$out" | grep -c 'image: "ghcr.io/artyomsv/spire-[a-z-]*:TEST-tag"')"
    if [ "$n" -eq 4 ]; then
        pass "a set image.tag wins over the appVersion (4 images)"
    else
        fail "a set image.tag should name all 4 images, found $n"
    fi
    rm -rf "$copy"

    # 11 — ui.service: LoadBalancer with source ranges renders both; ranges on a ClusterIP render none.
    out="$(render values-simple.yaml --set ui.service.type=LoadBalancer \
        --set 'ui.service.loadBalancerSourceRanges={192.0.2.0/24}' \
        --set ui.service.annotations.TEST-annotation=TEST)"
    svc="$(object "$out" Service spire-ui)"
    if printf '%s\n' "$svc" | matches -x '  type: LoadBalancer' \
        && printf '%s\n' "$svc" | grep -A1 -x '  loadBalancerSourceRanges:' | matches -x '    - 192.0.2.0/24' \
        && printf '%s\n' "$svc" | matches -x '    TEST-annotation: TEST'; then
        pass "ui.service LoadBalancer renders its type, source ranges and annotations"
    else
        fail "ui.service LoadBalancer did not render type, ranges and annotations: $svc"
    fi
    if external_services "$out" | matches -x 'spire-ui'; then
        pass "spire-ui is seen as external when its type is LoadBalancer"
    else
        fail "external_services does not see a LoadBalancer spire-ui, so check 5 is blind"
    fi
    only_ui_external "$out" "spire-ui as LoadBalancer"
    out="$(render values-simple.yaml --set 'ui.service.loadBalancerSourceRanges={192.0.2.0/24}')"
    if printf '%s' "$out" | matches 'loadBalancerSourceRanges'; then
        fail "loadBalancerSourceRanges rendered on a ClusterIP Service"
    else
        pass "loadBalancerSourceRanges renders only for a LoadBalancer"
    fi

    # 12 — extraEnv and extraEnvFrom reach their own service and no other.
    local service d
    for service in orchestrator gateway worker ui; do
        out="$(render values-simple.yaml \
            --set "$service.extraEnv[0].name=TEST_EXTRA_ENV" --set "$service.extraEnv[0].value=TEST" \
            --set "$service.extraEnvFrom[0].configMapRef.name=TEST-extra-config")"
        for d in spire-orchestrator spire-gateway spire-worker spire-ui; do
            if [ "$d" = "spire-$service" ]; then
                present "$out" "$d" 'name: TEST_EXTRA_ENV'
                present "$out" "$d" 'name: TEST-extra-config'
            else
                absent "$out" "$d" 'TEST_EXTRA_ENV'
                absent "$out" "$d" 'TEST-extra-config'
            fi
        done
    done

    # 13 — the refusals are narrow: the same shapes aimed at another Secret, or on a service that
    # holds the master keyset anyway, render. A refusal that fired on every secretKeyRef would pass
    # self_test and break every real use.
    local args
    for args in \
        'gateway.extraEnv[0].name=TEST_EXTRA_ENV gateway.extraEnv[0].valueFrom.secretKeyRef.name=TEST-other-secret gateway.extraEnv[0].valueFrom.secretKeyRef.key=TEST' \
        'gateway.extraEnvFrom[0].secretRef.name=TEST-other-secret' \
        'orchestrator.extraEnvFrom[0].secretRef.name=TEST-spire-secrets' \
        'postgres.gatewayPasswordSecret.name=TEST-other-secret postgres.gatewayPasswordSecret.key=password'; do
        local sets=() a
        for a in $args; do sets+=(--set "$a"); done
        out="$(render values-simple.yaml "${sets[@]}")"
        if [ $? -eq 0 ]; then
            pass "renders: $args"
        else
            fail "refused a shape that must render ($args): $(printf '%s' "$out" | grep Error)"
        fi
    done

    # 14 — the password references read any Secret and key, and only where they belong.
    out="$(render values-simple.yaml \
        --set postgres.passwordSecret.name=TEST-db-app --set postgres.passwordSecret.key=password \
        --set postgres.gatewayPasswordSecret.name=TEST-db-gateway --set postgres.gatewayPasswordSecret.key=password)"
    expect_ref "$out" spire-orchestrator QUARKUS_DATASOURCE_PASSWORD TEST-db-app/password
    expect_ref "$out" spire-worker       QUARKUS_DATASOURCE_PASSWORD TEST-db-app/password
    expect_ref "$out" spire-gateway      QUARKUS_DATASOURCE_PASSWORD TEST-db-gateway/password

    # 15 — the storage classes reach their PVC.
    out="$(render values-simple.yaml --set kafka.storageClass=TEST-kafka-sc --set postgres.storageClass=TEST-pg-sc)"
    if object "$out" StatefulSet spire-redpanda | matches -x '        storageClassName: "TEST-kafka-sc"' \
        && object "$out" StatefulSet spire-postgres | matches -x '        storageClassName: "TEST-pg-sc"'; then
        pass "kafka.storageClass and postgres.storageClass reach their PVCs"
    else
        fail "a storage class did not reach its PVC"
    fi

    # 16 — the CloudNativePG example, rendered with NO --set so a value it forgets fails here.
    local cnpg rc
    cnpg="$(helm template spire "$CHART" -f "$CHART/values-production.yaml" \
        -f "$REPO/deploy/examples/cloudnative-pg/values.yaml" 2>&1)"
    rc=$?
    if [ "$rc" -ne 0 ]; then
        fail "the CloudNativePG example does not render on its own: $(printf '%s' "$cnpg" | grep Error)"
        return
    fi
    pass "the CloudNativePG example renders with no --set"
    if printf '%s' "$cnpg" | matches 'name: spire-gateway-role'; then
        fail "the CloudNativePG example renders the gateway-role Job; its owner cannot CREATE ROLE"
    else
        pass "the CloudNativePG example has no gateway-role Job"
    fi
    if printf '%s\n' "$cnpg" | matches -x 'kind: Ingress'; then
        fail "the CloudNativePG example renders an Ingress"
    else
        pass "the CloudNativePG example has no Ingress"
    fi
    if [ -n "$(object "$cnpg" StatefulSet spire-redpanda)" ]; then
        pass "the CloudNativePG example bundles Redpanda"
    else
        fail "the CloudNativePG example has no Redpanda StatefulSet"
    fi
    if [ -z "$(object "$cnpg" StatefulSet spire-postgres)" ] && ! printf '%s' "$cnpg" | matches 'spire-keycloak'; then
        pass "the CloudNativePG example bundles neither Postgres nor Keycloak"
    else
        fail "the CloudNativePG example bundles Postgres or Keycloak"
    fi
    expect_ref "$cnpg" spire-orchestrator QUARKUS_DATASOURCE_PASSWORD spire-db-app/password
    expect_ref "$cnpg" spire-worker       QUARKUS_DATASOURCE_PASSWORD spire-db-app/password
    expect_ref "$cnpg" spire-gateway      QUARKUS_DATASOURCE_PASSWORD spire-db-gateway/password
}

# 11 + 12 — what a first install on a real cluster needs, which kind's world-writable local volumes
# and resolv.conf hide.
check_first_install() {
    local out ui pod
    out="$(render values-simple.yaml)"
    ui="$(deployment "$out" spire-ui)"
    for svc in orchestrator gateway worker; do
        if printf '%s\n' "$ui" | matches -E "value: http://spire-$svc\.\\\$\(SPIRE_POD_NAMESPACE\)\.svc\.[a-z0-9.-]+:8080\$"; then
            pass "the dashboard proxy addresses spire-$svc by fully qualified name"
        else
            fail "the dashboard proxy addresses spire-$svc by a short name nginx's resolver cannot find"
        fi
    done
    for pair in postgres:999 redpanda:101; do
        pod="$(object "$out" StatefulSet "spire-${pair%%:*}")"
        if printf '%s\n' "$pod" | matches "fsGroup: ${pair##*:}\$"; then
            pass "spire-${pair%%:*} owns its volume (fsGroup ${pair##*:})"
        else
            fail "spire-${pair%%:*} has no fsGroup ${pair##*:}: a root-owned volume stops it"
        fi
    done
}

check_repo_config() {
    local conf; conf="$(cat "$NGINX")"

    # 0 — the e2e suite's SSRF-guard relaxation must never reach a packaged run.
    #
    # deploy/compose.e2e.yml sets SPIRE_SECURITY_ALLOW_INSECURE_PROVIDER_URLS=true so a
    # Docker-network GitLab can be registered. That is correct THERE and nowhere else: an operator
    # who inherited it would be running with the guard on operator-supplied provider base URLs
    # switched off, and nothing would say so. It is a literal rather than ${VAR} in the overlay
    # precisely so no .env value can turn it on — this asserts the other half, that the string does
    # not appear in the files a packaged deployment is built from.
    local packaged
    for packaged in "$REPO/deploy/compose.yml" "$REPO/deploy/compose.ghcr.yml" \
                    "$REPO/deploy/compose.shared.yml" "$REPO/deploy/compose.worker.yml" \
                    "$REPO/deploy/.env.example"; do
        if grep -q 'SPIRE_SECURITY_ALLOW_INSECURE_PROVIDER_URLS' "$packaged" 2>/dev/null; then
            fail "$(basename "$packaged") mentions SPIRE_SECURITY_ALLOW_INSECURE_PROVIDER_URLS — that "\
"relaxation belongs to deploy/compose.e2e.yml alone"
        else
            pass "$(basename "$packaged") does not relax the provider-URL guard"
        fi
    done

    # 6 — the nginx template: every prefix routed, /webhooks before the SPA fallback, the six proxied
    # headers set on the server block with the right values and set NOWHERE else, an unpinned Host
    # forwarded with its port, Connection answered per request, and X-Forwarded-Proto NOT derived
    # from $scheme.
    #
    # Not covered here, deliberately: the proxy buffer sizes. They only manifest against a real
    # chunked OIDC session cookie, which needs a completed login round-trip through a live identity
    # provider — neither this script nor deploy/e2e.sh performs one. Tracked in techdebt/global/,
    # not silently omitted.
    local prefix
    for prefix in '/webhooks' '/api' '/gw' '/wk'; do
        if printf '%s' "$conf" | matches "location $prefix"; then
            pass "nginx routes $prefix"
        else
            fail "nginx does not route $prefix"
        fi
    done

    if printf '%s' "$conf" | matches 'X-Forwarded-Proto \$scheme'; then
        fail 'nginx derives X-Forwarded-Proto from $scheme, clobbering an upstream TLS terminator'
    else
        pass 'X-Forwarded-Proto passes an upstream value through'
    fi

    # The six proxied headers, asserted BY VALUE and BY SCOPE — and the scope half is the point.
    #
    # nginx inherits proxy_set_header from an outer level only when the inner level defines none of
    # its own, so a single proxy_set_header inside a location silently discards all six at once:
    # Host falls back to $proxy_host, the upstream NAME, and redirect_uri points at a backend port
    # no realm can match. That is what shipped. The rule the template keeps is therefore "the server
    # block sets all six, no location sets any", and these are its two halves — everything before
    # the first location must carry each header with its exact value, and nothing from the first
    # location onwards may carry a proxy_set_header at all.
    #
    # By value, because names alone let the regression through: an earlier form asked only whether a
    # location mentioned Host, so dropping X-Forwarded-Proto passed — and a service then derives the
    # scheme from its own connection, minting an http:// redirect_uri behind a TLS Ingress and
    # breaking ONLY there. Neither half is a file-wide grep either: with the scope unanchored, the
    # right value anywhere in the file satisfied a check about the server block.
    local server_scope after_locations set_here header
    server_scope="$(printf '%s' "$conf" | sed -n '/^server {/,/^[[:space:]]*location[[:space:]]/p')"
    after_locations="$(printf '%s' "$conf" | sed -n '/^[[:space:]]*location[[:space:]]/,$p')"
    set_here="$(printf '%s' "$server_scope" | grep -E '^[[:space:]]*proxy_set_header' \
        | sed 's/;[[:space:]]*$//; s/^[[:space:]]*//; s/[[:space:]][[:space:]]*/ /g')"
    for header in \
        'Host $spire_host' \
        'X-Forwarded-Host $spire_host' \
        'X-Forwarded-Proto $spire_fwd_proto' \
        'X-Forwarded-For $proxy_add_x_forwarded_for' \
        'Upgrade $http_upgrade' \
        'Connection $spire_conn'; do
        if printf '%s\n' "$set_here" | matches -xF "proxy_set_header $header"; then
            pass "the server block sets $header"
        else
            fail "the server block does not set '$header' — every location inherits that gap"
        fi
    done

    local leaked
    leaked="$(printf '%s' "$after_locations" | grep -E '^[[:space:]]*proxy_set_header' \
        | sed 's/^[[:space:]]*//' | tr '\n' ' ')"
    if [ -z "$leaked" ]; then
        pass 'no location sets a header of its own, so all six inherit everywhere'
    else
        fail "a location sets its own header, which discards all six from the server block: $leaked"
    fi

    # $host drops the port, so a dashboard on any port but 80 would produce a callback the realm
    # cannot match; $http_host carries it. That value now reaches Host through the pinning maps, so
    # this reads the fallback arm — the one every deployment that does not set SPIRE_PUBLIC_HOST
    # takes. Passing this with $host is how the packaged stack shipped a login that worked on port
    # 80 alone.
    local host_map conn_map
    host_map="$(printf '%s' "$conf" | sed -n '/^map \$spire_pinned_host \$spire_host {/,/^}/p')"
    if printf '%s' "$host_map" | matches -F '$http_host;'; then
        pass 'an unpinned Host is forwarded with its port'
    else
        fail 'an unpinned Host is not forwarded with its port — the callback would drop it'
    fi

    # Connection is answered per request. A literal "upgrade" on the server block would be sent on
    # EVERY request, /webhooks and /wk included, telling them to switch protocols for nothing.
    conn_map="$(printf '%s' "$conf" | sed -n '/^map \$http_upgrade \$spire_conn {/,/^}/p')"
    if printf '%s' "$conn_map" | matches 'default upgrade;' && printf '%s' "$conn_map" | matches 'close;'; then
        pass 'Connection upgrades only when the request does'
    else
        fail 'Connection is not mapped from $http_upgrade — a literal would reach every request'
    fi

    local webhook_line spa_line
    webhook_line="$(grep -n 'location /webhooks' "$NGINX" | head -1 | cut -d: -f1)"
    spa_line="$(grep -n 'location / {' "$NGINX" | head -1 | cut -d: -f1)"
    if [ -n "$webhook_line" ] && [ -n "$spa_line" ] && [ "$webhook_line" -lt "$spa_line" ]; then
        pass "/webhooks precedes the SPA fallback (lines $webhook_line < $spa_line)"
    else
        fail "/webhooks does not precede the SPA fallback (webhook=$webhook_line spa=$spa_line)"
    fi

    # A page with no Cache-Control may be shown from the browser's own copy after a release, and that
    # copy names the files of the old one.
    if printf '%s' "$conf" | sed -n '/^[[:space:]]*location \/ {/,/}/p' \
        | matches -E '^[[:space:]]*add_header Cache-Control "no-cache";'; then
        pass 'the browser asks for the dashboard page again before it shows its copy'
    else
        fail 'the dashboard page has no Cache-Control — a browser may show the old release after an upgrade'
    fi

    # 7 — three distinct cookie paths, read from the services' own config since they are baked into
    # the images rather than templated.
    local paths
    paths="$(grep -h 'cookie-path:' \
        "$REPO"/spire-gateway/src/main/resources/application.yml \
        "$REPO"/spire-orchestrator/src/main/resources/application.yml \
        "$REPO"/spire-review-worker/src/main/resources/application.yml \
        | awk '{print $2}' | sort -u | wc -l)"
    if [ "$paths" -eq 3 ]; then
        pass "three distinct cookie paths"
    else
        fail "expected 3 distinct cookie paths, found $paths"
    fi
}

# ---------------------------------------------------------------------------------------------------
# The run worker (M5): the one workload that may create pods. What the chart must hold, in rendered
# shape: a Role with exactly the verbs below in a namespace of its own and nothing cluster-wide, a
# namespace that enforces the restricted Pod Security level, a default-deny that selects every pod and
# allows nothing, unit images pinned to the chart's version, and no harness name in any template.
# ---------------------------------------------------------------------------------------------------
RUN_NS=test-spire-runs
RELEASE_NS=test-release

# The run worker on, in a run namespace that is not the release's.
run_on() {   # run_on [extra helm args...]
    render values-simple.yaml --namespace "$RELEASE_NS" \
        --set runWorker.enabled=true --set runWorker.runs.namespace="$RUN_NS" "$@"
}

# The Role's rules, one per line: "<apiGroups>|<resources>=<verbs>", sorted.
role_rules() {   # role_rules <rendered>
    object "$1" Role spire-run-worker | awk '
        function items(line) { sub(/^[^[]*\[/, "", line); sub(/\].*$/, "", line); gsub(/[" ]/, "", line); return line }
        /^ *- apiGroups:/ { g = items($0) }
        /^ *resources:/   { r = items($0) }
        /^ *verbs:/       { print g "|" r "=" items($0) }
    ' | LC_ALL=C sort
}

# What the Role may do, exactly (the spec's RBAC table). Verbs are sorted in the template.
EXPECTED_RULES='|configmaps=create,delete,get,list,patch
|configmaps/finalizers=update
|persistentvolumeclaims=create,delete,list
|pods=create,delete,get,list,watch
|pods/log=get
|secrets=create,delete
networking.k8s.io|networkpolicies=create,delete,list'

check_run_rbac() {   # check_run_rbac <rendered with the run worker on>
    local out="$1" rules role binding want res
    role="$(object "$out" Role spire-run-worker)"
    binding="$(object "$out" RoleBinding spire-run-worker)"
    rules="$(role_rules "$out")"
    want="$(printf '%s\n' "$EXPECTED_RULES" | LC_ALL=C sort)"
    if [ -z "$role" ]; then fail "no Role spire-run-worker is rendered"; return; fi

    if [ "$rules" = "$want" ]; then
        pass "the run worker's Role holds exactly the spec's rules"
    else
        fail "the run worker's Role rules differ from the spec's table. Got: $(printf '%s' "$rules" | tr '\n' ' ') Want: $(printf '%s' "$want" | tr '\n' ' ')"
    fi
    for res in pods/exec pods/attach pods/portforward; do
        if printf '%s\n' "$rules" | matches "$res"; then
            fail "the run worker's Role grants $res"
        else
            pass "the run worker's Role has no $res"
        fi
    done
    if printf '%s\n' "$rules" | matches -E '\|secrets=.*(get|list|watch)'; then
        fail "the run worker's Role may read secrets (get, list or watch)"
    else
        pass "the run worker's Role cannot get, list or watch secrets"
    fi
    if printf '%s\n' "$rules" | matches -E '\|networkpolicies=.*patch'; then
        fail "the run worker's Role may patch networkpolicies"
    else
        pass "the run worker's Role cannot patch networkpolicies"
    fi
    if printf '%s\n' "$role" | matches -x "  namespace: $RUN_NS" \
        && printf '%s\n' "$binding" | matches -x "  namespace: $RUN_NS"; then
        pass "the Role and its RoleBinding are in the run namespace"
    else
        fail "the Role or the RoleBinding is not in the run namespace $RUN_NS"
    fi
    if printf '%s\n' "$binding" | matches -x "    namespace: $RELEASE_NS" \
        && printf '%s\n' "$binding" | matches -x '    name: spire-run-worker'; then
        pass "the RoleBinding names the run worker's ServiceAccount in the release namespace"
    else
        fail "the RoleBinding does not name ServiceAccount spire-run-worker in $RELEASE_NS"
    fi
    if printf '%s\n' "$out" | matches -E '^kind: Cluster(Role|RoleBinding)$'; then
        fail "a ClusterRole or ClusterRoleBinding is rendered; the run worker's rights are one namespace's"
    else
        pass "no ClusterRole and no ClusterRoleBinding"
    fi
}

check_run_namespace() {   # check_run_namespace <rendered with the run worker on>
    local out="$1" ns np
    ns="$(object "$out" Namespace "$RUN_NS")"
    if printf '%s\n' "$ns" | matches -x '    pod-security.kubernetes.io/enforce: restricted'; then
        pass "the run namespace enforces the restricted Pod Security level"
    else
        fail "the run namespace does not carry pod-security.kubernetes.io/enforce: restricted"
    fi
    np="$(object "$out" NetworkPolicy default-deny)"
    if printf '%s\n' "$np" | matches -x "  namespace: $RUN_NS" && printf '%s\n' "$np" | matches -x '  podSelector: {}'; then
        pass "default-deny selects every pod of the run namespace"
    else
        fail "default-deny does not select every pod of $RUN_NS"
    fi
    if printf '%s\n' "$np" | matches -x '    - Ingress' && printf '%s\n' "$np" | matches -x '    - Egress' \
        && ! printf '%s\n' "$np" | matches -E '^  (ingress|egress):'; then
        pass "default-deny covers both directions and allows nothing"
    else
        fail "default-deny allows something, or does not cover both directions"
    fi
    local quota key want
    quota="$(object "$out" ResourceQuota spire-run-units)"
    if printf '%s\n' "$quota" | matches -x "  namespace: $RUN_NS"; then
        pass "the ResourceQuota spire-run-units is in the run namespace"
    else
        fail "no ResourceQuota spire-run-units in the run namespace $RUN_NS"
    fi
    for key in pods requests.cpu requests.memory limits.cpu limits.memory persistentvolumeclaims requests.storage; do
        if printf '%s\n' "$quota" | matches -Ex "    ${key//./\\.}: \"[^\"]+\""; then
            pass "the run namespace's quota sets $key"
        else
            fail "the run namespace's quota lacks $key"
        fi
    done
    # Two reviews and one factory run at their limits, twice, with a seat sign-in and a self-check, and room left for the
    # publisher of a delivery.
    for want in 'pods: "27"' 'requests.cpu: "4"' 'requests.memory: "10Gi"' 'limits.cpu: "32"' 'limits.memory: "35Gi"' \
        'persistentvolumeclaims: "13"' 'requests.storage: "26Gi"'; do
        if printf '%s\n' "$quota" | matches -Fx "    $want"; then
            pass "the default quota has $want"
        else
            fail "the default quota does not have $want"
        fi
    done
    # An internal package registry for an agent: named only when set, under the name the run worker reads.
    if [ -z "$(env_value "$out" spire-run-worker SPIRE_RUN_K8S_EGRESS_AGENT_CIDRS)" ] \
        && [ "$(env_value "$(run_on --set 'runWorker.runs.egress.agentCidrs={10.20.30.40/32,10.20.30.41/32}')" \
            spire-run-worker SPIRE_RUN_K8S_EGRESS_AGENT_CIDRS)" = "10.20.30.40/32,10.20.30.41/32" ]; then
        pass "agentCidrs reaches the run worker, and is absent when empty"
    else
        fail "agentCidrs does not reach the run worker as SPIRE_RUN_K8S_EGRESS_AGENT_CIDRS"
    fi
    check_run_store_egress "$out"
}

# The way to a private build store: absent by default, and each of its two shapes under the names the run worker reads.
check_run_store_egress() {   # check_run_store_egress <default render>
    local block pods shape='runWorker.runs.egress.store'
    if deployment "$1" spire-run-worker | matches -- SPIRE_RUN_K8S_EGRESS_STORE_; then
        fail "a build store's way out is open although none is set"
    else
        pass "no way to a private build store is open by default"
    fi
    block="$(run_on --set "$shape.cidr=10.20.30.40/32" --set "$shape.port=9000")"
    pods="$(run_on --set "$shape.namespace=test-store" --set "$shape.podLabels.app=test-s3" \
        --set "$shape.podLabels.app\.kubernetes\.io/name=test-name" \
        --set "$shape.podLabels.part=test-main" --set "$shape.port=8333")"
    if [ "$(store_egress "$block")" = "10.20.30.40/32|||9000" ]; then
        pass "a build store's block reaches the run worker"
    else
        fail "a build store's block does not reach the run worker: $(store_egress "$block")"
    fi
    if [ "$(store_egress "$pods")" = "|test-store|app=test-s3,app.kubernetes.io/name=test-name,part=test-main|8333" ]; then
        pass "a build store's pods reach the run worker"
    else
        fail "a build store's pods do not reach the run worker: $(store_egress "$pods")"
    fi
}

store_egress() {   # store_egress <rendered>: cidr|namespace|labels|port
    local name values=""
    for name in CIDR NAMESPACE POD_LABELS PORT; do
        values="$values|$(env_value "$1" spire-run-worker "SPIRE_RUN_K8S_EGRESS_STORE_$name")"
    done
    printf '%s' "${values#|}"
}

# The value of one env entry of a Deployment, without its quotes.
env_value() {   # env_value <rendered> <deployment> <env name>
    deployment "$1" "$2" | grep -A1 -x -- " *- name: $3" | sed -n 's/^ *value: "\{0,1\}\([^"]*\)"\{0,1\}$/\1/p'
}

# The pod template's labels of a Deployment, one "key=value" per line, sorted.
pod_labels() {   # pod_labels <rendered> <deployment>
    deployment "$1" "$2" | awk '
        /^  template:$/ { t = 1; next }
        t && /^      labels:$/ { l = 1; next }
        l && /^        [^ ]/ { line = substr($0, 9); sub(/: /, "=", line); gsub(/"/, "", line); print line; next }
        { l = 0 }
    ' | LC_ALL=C sort
}

# One field of a probe of the run worker (startupProbe, livenessProbe), empty when it is not set.
probe_field() {   # probe_field <deployment text> <probe> <field>
    printf '%s\n' "$1" | awk -v probe="$2" -v f="$3" '
        $0 == ("          " probe ":") { p = 1; next }
        p && /^          [^ ]/ { p = 0 }
        p && $1 == (f ":") { print $2 }
    '
}

startup_probe_field() {   # startup_probe_field <deployment text> <field>
    probe_field "$1" startupProbe "$2"
}

# The run worker's JVM start, in seconds, before its self-check begins (an allowance, not a measurement).
RUN_WORKER_JVM_START=120

# A default of the run worker's own config, in seconds ("${VAR:300s}" in its application.yml).
run_worker_default_seconds() {   # run_worker_default_seconds <variable>
    sed -n "s/.*\${$1:\([0-9][0-9]*\)s}.*/\1/p" "$REPO/spire-run-worker/src/main/resources/application.yml" | head -1
}

# A duration as the run worker reads one, in seconds: 300, 300s, 5m, 1h, PT300S or PT5M. Empty when it is
# any other shape, so the caller reports it unread rather than guessing.
duration_seconds() {   # duration_seconds <value>
    local value number unit
    value="$(printf '%s' "$1" | tr '[:lower:]' '[:upper:]')"
    value="${value#PT}"
    number="${value%[SMH]}"
    unit="${value#"$number"}"
    case "$number" in ''|*[!0-9]*) return ;; esac
    case "$unit" in
        ''|S) echo "$number" ;;
        M) echo $(( number * 60 )) ;;
        H) echo $(( number * 3600 )) ;;
    esac
}

# A run worker timeout in seconds as the rendered pod sets it: its extraEnv value when the render names the
# variable, else the worker's own default. A name with no plain value (a valueFrom) is unread: empty. An
# extraEnvFrom Secret or ConfigMap is not in the render, so a value there is not seen.
run_worker_seconds() {   # run_worker_seconds <rendered> <variable>
    local value
    if ! deployment "$1" spire-run-worker | matches -E "^ *- name: $2$"; then
        run_worker_default_seconds "$2"
        return
    fi
    value="$(env_value "$1" spire-run-worker "$2")"
    [ -n "$value" ] && duration_seconds "$value"
}

# What the run worker's pod must hold for the Kubernetes arm's startup: the seal's node canary as the value
# says, no self-check switch (the chart never skips it), the self-check's worker labels equal to the pod's own,
# and a startup probe long enough for the self-check to finish before the liveness probe may kill the pod.
check_run_worker_pod() {   # check_run_worker_pod <rendered with the run worker on>
    local out="$1" dep got want
    dep="$(deployment "$out" spire-run-worker)"
    got="$(env_value "$out" spire-run-worker SPIRE_RUN_K8S_SEAL_NODE_CANARY)"
    if [ "$got" = kubelet ]; then
        pass "SPIRE_RUN_K8S_SEAL_NODE_CANARY is kubelet by default"
    else
        fail "SPIRE_RUN_K8S_SEAL_NODE_CANARY is '$got', expected kubelet"
    fi
    got="$(env_value "$out" spire-run-worker SPIRE_RUN_CREDENTIAL_PROXY_MODE)"
    if [ "$got" = ALL ]; then
        pass "SPIRE_RUN_CREDENTIAL_PROXY_MODE is ALL: no agent holds a model credential"
    else
        fail "SPIRE_RUN_CREDENTIAL_PROXY_MODE is '$got', expected ALL; the arm would refuse every specification and plan run"
    fi
    got="$(env_value "$out" spire-run-worker SPIRE_RUN_BUILD_LANE)"
    if [ "$got" = on ]; then
        pass "SPIRE_RUN_BUILD_LANE is on by default"
    else
        fail "SPIRE_RUN_BUILD_LANE is '$got', expected on"
    fi
    got="$(run_on --set-string runWorker.hostId=TEST-host)" || fail "a render with runWorker.hostId was refused"
    got="$(env_value "$got" spire-run-worker SPIRE_RUN_HOST_ID)"
    if [ "$got" = TEST-host ]; then
        pass "SPIRE_RUN_HOST_ID is runWorker.hostId"
    else
        fail "SPIRE_RUN_HOST_ID is '$got', expected TEST-host: two run namespaces of one name would count as one host"
    fi
    got="$(env_value "$out" spire-run-worker SPIRE_RUN_K8S_DISK_SIZE)"
    if [ "$got" = 2Gi ]; then
        pass "SPIRE_RUN_K8S_DISK_SIZE is 2Gi by default"
    else
        fail "SPIRE_RUN_K8S_DISK_SIZE is '$got', expected 2Gi"
    fi
    got="$(env_value "$out" spire-run-worker SPIRE_RUN_HELD_RETENTION)"
    if [ "$got" = 7d ]; then
        pass "SPIRE_RUN_HELD_RETENTION is 7d by default"
    else
        fail "SPIRE_RUN_HELD_RETENTION is '$got', expected 7d"
    fi
    if printf '%s\n' "$dep" | matches -E '^ *- name: SPIRE_RUN_K8S_DISK_STORAGE_CLASS$'; then
        fail "the default chart names a storage class; it must leave the choice to the cluster"
    else
        pass "the default chart leaves the run disk's storage class to the cluster"
    fi
    if printf '%s\n' "$dep" | matches -E '^ *- name: SPIRE_RUN_K8S_SELF_CHECK$'; then
        fail "the chart sets SPIRE_RUN_K8S_SELF_CHECK on the run worker; it must never skip the self-check"
    else
        pass "the chart leaves SPIRE_RUN_K8S_SELF_CHECK unset (enforce)"
    fi

    got="$(env_value "$out" spire-run-worker SPIRE_RUN_HEARTBEAT_SELF_EXIT)"
    if [ "$got" = off ]; then
        pass "SPIRE_RUN_HEARTBEAT_SELF_EXIT is off: the liveness probe restarts a worker that cannot write its heartbeat"
    else
        fail "SPIRE_RUN_HEARTBEAT_SELF_EXIT is '$got', expected off; a self-exit would race the liveness probe"
    fi

    # A slow answer must not count as a dead worker: the restart would cut its runs.
    got="$(probe_field "$dep" livenessProbe timeoutSeconds)"
    if [ "$got" = 5 ]; then
        pass "the run worker has 5 s to answer its liveness probe"
    else
        fail "the liveness probe's timeoutSeconds is '$got', expected 5"
    fi

    got="$(env_value "$out" spire-run-worker SPIRE_RUN_K8S_SELF_CHECK_WORKER_LABELS | tr ',' '\n' | sed '/^$/d' | LC_ALL=C sort)"
    want="$(pod_labels "$out" spire-run-worker)"
    if [ -n "$want" ] && [ "$got" = "$want" ]; then
        pass "SPIRE_RUN_K8S_SELF_CHECK_WORKER_LABELS equals the run worker pod's own labels"
    else
        fail "SPIRE_RUN_K8S_SELF_CHECK_WORKER_LABELS ($(printf '%s' "$got" | tr '\n' ' ')) differs from the run worker pod's labels ($(printf '%s' "$want" | tr '\n' ' '))"
    fi

    # The budget is the rendered probe's (periodSeconds x failureThreshold), so a --set of startupSeconds is
    # measured too; the two timeouts are the rendered extraEnv's when it sets them.
    local period threshold delay budget start deadline needed
    period="$(startup_probe_field "$dep" periodSeconds)"
    threshold="$(startup_probe_field "$dep" failureThreshold)"
    delay="$(startup_probe_field "$dep" initialDelaySeconds)"
    start="$(run_worker_seconds "$out" SPIRE_RUN_K8S_UNIT_START_TIMEOUT)"
    deadline="$(run_worker_seconds "$out" SPIRE_RUN_K8S_SEAL_DEADLINE)"
    if [ -z "$period" ] || [ -z "$threshold" ] || [ -z "$start" ] || [ -z "$deadline" ]; then
        fail "the startup probe budget could not be read (period '$period', threshold '$threshold', start timeout '$start', seal deadline '$deadline')"
        return
    fi
    # Only digits may reach the arithmetic: Bash runs a command that hides in an array subscript there.
    case "${delay:-0}$period$threshold" in *[!0-9]*)
        fail "the startup probe's numbers are not whole numbers (delay '$delay', period '$period', threshold '$threshold')"
        return ;;
    esac
    budget=$(( ${delay:-0} + period * threshold ))
    needed=$(( RUN_WORKER_JVM_START + start + deadline ))
    if [ "$budget" -ge "$needed" ]; then
        pass "the startup probe covers the JVM start, the unit start timeout and the seal deadline ($needed s)"
    else
        fail "the startup probe allows $budget s, less than the self-check needs: $RUN_WORKER_JVM_START + $start + $deadline = $needed s"
    fi
}

# One exact line of the run worker's Deployment.
has_line() {   # has_line <deployment text> <line> <what it means>
    if printf '%s\n' "$1" | matches -Fx -- "$2"; then pass "$3"; else fail "not true: $3. Expected the line '$2'"; fi
}

lacks() {   # lacks <deployment text> <pattern> <what its absence means>
    if printf '%s\n' "$1" | matches -- "$2"; then fail "not true: $3. Found '$2'"; else pass "$3"; fi
}

# What lets the old run worker finish its work when a deploy replaces it. That the time is long enough for a run is not
# computed here: the worker refuses a shorter one at its start, and RunAckBudgetShippedTest holds the default.
check_run_drain() {   # check_run_drain <rendered with the run worker on>
    local dep seconds grace life probe
    dep="$(deployment "$1" spire-run-worker)"
    seconds="$(env_value "$1" spire-run-worker SPIRE_RUN_DRAIN_SECONDS)"
    case "$seconds" in ''|0|*[!0-9]*)
        fail "SPIRE_RUN_DRAIN_SECONDS is '$seconds', expected the time of a drain"
        return ;;
    esac
    grace=$((seconds + 90))
    has_line "$dep" '    rollingUpdate: {maxSurge: 1, maxUnavailable: 0}' "the old run worker stops only when the new one is ready"
    has_line "$dep" "      terminationGracePeriodSeconds: $grace" "the pod has the drain and 90 s for its stop"
    has_line "$dep" '            preStop:' "the pod drains before it is stopped"
    has_line "$dep" "                command: [\"/usr/local/bin/spire-drain\", \"$seconds\"]" "the hook drains for as long as the worker was told"
    for probe in livenessProbe startupProbe; do
        if [ "$(probe_field "$dep" "$probe" terminationGracePeriodSeconds)" = 90 ]; then
            pass "a restart by the $probe has 90 s and not a whole drain"
        else
            fail "a restart by the $probe has not 90 s but '$(probe_field "$dep" "$probe" terminationGracePeriodSeconds)'"
        fi
    done
    # The kubelet does not renew the token of a pod that is ending. It renews one with a fifth of its life left.
    has_line "$dep" '      automountServiceAccountToken: false' "the default token of the cluster is not mounted beside the chart's own"
    has_line "$dep" '              mountPath: /var/run/secrets/kubernetes.io/serviceaccount' "the token is where the Kubernetes client looks for it"
    has_line "$dep" '                  name: kube-root-ca.crt' "the API server's certificate is beside the token"
    has_line "$dep" '                    - path: namespace' "the pod's namespace is beside the token"
    life="$(printf '%s\n' "$dep" | sed -n 's/^ *expirationSeconds: \([0-9][0-9]*\)$/\1/p')"
    if [ "${life:-0}" -ge $((5 * grace)) ]; then
        pass "a fifth of the token's life covers the whole ending of the pod"
    else
        fail "the token lives '$life' s, less than five times the pod's ending of $grace s"
    fi
}

# A drain that is too short for a run must reach the worker, which refuses it and names the number it needs. Kubernetes
# refuses a token of less than 600 s, and the pod would then never start.
check_run_short_drain() {
    local value life
    for value in 1 9; do
        life="$(deployment "$(run_on --set runWorker.drainSeconds="$value")" spire-run-worker | sed -n 's/^ *expirationSeconds: \([0-9][0-9]*\)$/\1/p')"
        if [ "$life" = 600 ]; then
            pass "with a drain of $value s the token lives 600 s, the least that Kubernetes gives"
        else
            fail "with a drain of $value s the token lives '$life' s, expected 600"
        fi
    done
}

# No drain: the pod and the quota of a chart that had none. A missing value is that too, because helm upgrade
# --reuse-values brings the older chart's values, and its quota with them.
check_run_no_drain() {
    local value out dep file
    quota pods=10 requests.cpu=1650m requests.memory=4768Mi limits.cpu=15000m limits.memory=16576Mi \
        persistentvolumeclaims=2 requests.storage=4096Mi
    for value in 0 null; do
        if ! out="$(run_on "${QUOTA_ARGS[@]}" --set runWorker.drainSeconds="$value")"; then
            fail "drainSeconds $value with the smallest quota for each slot once was refused: $(printf '%s\n' "$out" | tail -1)"
            continue
        fi
        pass "drainSeconds $value takes the smallest quota for each slot once"
        dep="$(deployment "$out" spire-run-worker)"
        has_line "$dep" '      terminationGracePeriodSeconds: 90' "with drainSeconds $value the pod has 90 s to stop"
        has_line "$dep" '      automountServiceAccountToken: true' "with drainSeconds $value the pod has the default token"
        lacks "$dep" 'preStop:' "with drainSeconds $value the pod has no hook"
        lacks "$dep" 'serviceAccountToken:' "with drainSeconds $value the pod has no token of its own"
        lacks "$dep" '^            terminationGracePeriodSeconds:' "with drainSeconds $value no probe has a time of its own"
        if [ "$(env_value "$out" spire-run-worker SPIRE_RUN_DRAIN_SECONDS)" = 0 ]; then
            pass "with drainSeconds $value the run worker is told that it has none"
        else
            fail "with drainSeconds $value SPIRE_RUN_DRAIN_SECONDS is '$(env_value "$out" spire-run-worker SPIRE_RUN_DRAIN_SECONDS)'"
        fi
    done
    # The default quota of the chart before drainSeconds.
    quota pods=14 requests.cpu=2 requests.memory=5Gi limits.cpu=17 limits.memory=18Gi \
        persistentvolumeclaims=13 requests.storage=26Gi
    fits "the older chart's default quota with no drainSeconds" "${QUOTA_ARGS[@]}" --set runWorker.drainSeconds=null
    for value in -1 abc 1.5 100000; do
        too_small "a drain of $value" "runWorker.drainSeconds must be a whole number of seconds from 0 to 99999" \
            --set runWorker.drainSeconds="$value"
    done
    out="$(run_on --set runWorker.drainSeconds=TEST-secret)" || true
    if printf '%s\n' "$out" | matches -F -- 'TEST-secret'; then
        fail "a refused drain time is printed"
    else
        pass "a refused drain time is not printed"
    fi
    has_line "$(deployment "$(run_on --set runWorker.drainSeconds=99999)" spire-run-worker)" '      terminationGracePeriodSeconds: 100089' "the longest drain reaches the pod"
    # The same number from a values file reaches the template as a float.
    file="$(mktemp)"
    printf 'runWorker:\n  drainSeconds: 7200\n' > "$file"
    has_line "$(deployment "$(run_on -f "$file")" spire-run-worker)" '      terminationGracePeriodSeconds: 7290' "a drain set in a values file reaches the pod"
    rm -f "$file"
}

# Each unit image ends with the chart's version.
check_run_images() {   # check_run_images <rendered> <expected tag>
    local var line
    for var in SPIRE_PUBLISHER_IMAGE SPIRE_RUN_CREDENTIAL_PROXY_IMAGE SPIRE_RUN_EGRESS_IMAGE; do
        line="$(deployment "$1" spire-run-worker | grep -A1 -- "name: $var\$" | grep 'value:')"
        if printf '%s\n' "$line" | matches ":$2\"\$"; then
            pass "$var ends with the chart's appVersion"
        else
            fail "$var does not end with the chart's appVersion $2: $line"
        fi
    done
}

# 27 — no harness name in any template: a new harness is a value, never a template. The names are read
# from the enum, so a fifth harness is covered the day it is added.
check_no_harness_names() {   # reads the templates of ${RENDER_CHART:-$CHART}
    local enum names pattern hits
    enum="$REPO/spire-harness/src/main/java/dev/codespire/harness/HarnessType.java"
    names="$(sed -n 's/.*enum HarnessType *{\(.*\)}.*/\1/p' "$enum" | tr ',' '\n' | tr -d ' ' | sed '/^$/d')"
    if [ -z "$names" ]; then fail "no harness names could be read from HarnessType (this check would be vacuous)"; return; fi
    pattern="$(printf '%s\n' "$names" | tr 'A-Z' 'a-z' | sed 's/_/[-_ ]?/g' | paste -sd'|')"
    hits="$(grep -rniEw "($pattern)" "${RENDER_CHART:-$CHART}/templates" | head -3)"
    if [ -z "$hits" ]; then
        pass "no template names a harness ($(printf '%s' "$names" | tr '\n' ' '))"
    else
        fail "a template names a harness: $hits"
    fi
}

# Off, the default: the chart renders no run worker at all, even with a namespace named (the switch
# alone decides). Byte-identity with the committed manifests is render-manifests.sh --check.
check_run_off() {
    local out
    out="$(render values-simple.yaml --set runWorker.runs.namespace="$RUN_NS")"
    if printf '%s' "$out" | matches -Ei 'run-worker|SPIRE_RUN_RUNTIME|'"$RUN_NS"; then
        fail "the run worker or its namespace is rendered with runWorker.enabled false"
    else
        pass "runWorker.enabled false renders nothing of the run worker"
    fi
    if printf '%s' "$out" | matches -E '^kind: ResourceQuota$'; then
        fail "a ResourceQuota is rendered with the run worker off"
    else
        pass "runWorker.enabled false renders no ResourceQuota"
    fi
}

# --set-string arguments for keys of runWorker.runs.quota, in QUOTA_ARGS.
quota() {   # quota <key>=<value>...
    local pair key
    QUOTA_ARGS=()
    for pair in "$@"; do
        key="${pair%%=*}"
        QUOTA_ARGS+=(--set-string "runWorker.runs.quota.${key//./\\.}=${pair#*=}")
    done
}

# The run worker renders with these values.
fits() {   # fits <description> <helm args...>
    local what="$1" out
    shift
    if out="$(run_on "$@")"; then
        pass "$what is accepted"
    else
        fail "$what was refused: $(printf '%s\n' "$out" | tr '\n' ' ')"
    fi
}

# The render fails, and says so in these words.
too_small() {   # too_small <description> <message fragment> <helm args...>
    local what="$1" needle="$2" out
    shift 2
    if out="$(run_on "$@")"; then
        fail "$what is not refused with '$needle'"
    elif printf '%s' "$out" | matches -F -- "$needle"; then
        pass "$what is refused: $needle"
    else
        fail "$what is not refused with '$needle': $(printf '%s\n' "$out" | tail -1)"
    fi
}

# The smallest quota for the default slots, 2 reviews and 1 build. Each counts twice, for the run worker that drains and the
# new one: 6 units of 3 pods, one pod of a sign-in and 4 of a self-check.
SMALLEST_QUOTA=(pods=23 requests.cpu=3200m requests.memory=9152Mi limits.cpu=30500m limits.memory=33152Mi
    persistentvolumeclaims=4 requests.storage=8192Mi)
# The same quota with one key a step smaller, as "<key>=<too small>=<smallest>".
ONE_STEP_SMALLER=(pods=22=23 requests.cpu=3199m=3200m requests.memory=9151Mi=9152Mi limits.cpu=30499m=30500m
    limits.memory=33151Mi=33152Mi persistentvolumeclaims=3=4 requests.storage=8191Mi=8192Mi)
# Room for any number of slots used below.
WIDE_QUOTA=(pods=999 requests.cpu=999 requests.memory=999Gi limits.cpu=999 limits.memory=999Gi
    persistentvolumeclaims=999 requests.storage=999Gi)

# The two slot numbers of the run worker, "<builds>/<reviews>", rendered with these values and the wide quota.
slots_of() {   # slots_of <helm args...>
    local out
    quota "${WIDE_QUOTA[@]}"
    out="$(run_on "${QUOTA_ARGS[@]}" "$@")" || { printf 'refused: %s' "$(printf '%s\n' "$out" | tail -1)"; return; }
    printf '%s/%s' "$(env_value "$out" spire-run-worker SPIRE_RUN_BUILD_CONCURRENCY)" \
        "$(env_value "$out" spire-run-worker SPIRE_RUN_REVIEW_CONCURRENCY)"
}

# Each slot value reaches its own variable in plain decimal form, and only a whole number of at least 1 is taken.
check_run_slots() {
    local got value name file
    quota "${WIDE_QUOTA[@]}"
    got="$(env_value "$(run_on)" spire-run-worker SPIRE_RUN_BUILD_CONCURRENCY)"
    if [ "$got" = 1 ]; then
        pass "SPIRE_RUN_BUILD_CONCURRENCY is 1 by default"
    else
        fail "SPIRE_RUN_BUILD_CONCURRENCY is '$got' by default, expected 1"
    fi
    got="$(env_value "$(run_on)" spire-run-worker SPIRE_RUN_TOPIC_PARTITIONS)"
    if [ "$got" = 12 ]; then
        pass "the topics of the runs get at least 12 partitions"
    else
        fail "SPIRE_RUN_TOPIC_PARTITIONS is '$got', expected 12"
    fi
    got="$(slots_of --set runWorker.buildConcurrency=3 --set runWorker.reviewConcurrency=4)"
    if [ "$got" = 3/4 ]; then
        pass "buildConcurrency and reviewConcurrency reach the run worker"
    else
        fail "the slots of the run worker are '$got' (builds/reviews), expected the 3/4 that were set"
    fi
    # helm upgrade --reuse-values: the older chart's values have no such key. A null removes it, as there.
    got="$(slots_of --set runWorker.buildConcurrency=null --set runWorker.reviewConcurrency=null)"
    if [ "$got" = 1/2 ]; then
        pass "a missing slot number is the run worker's own default"
    else
        fail "the slots with no number set are '$got' (builds/reviews), expected 1/2"
    fi
    got="$(slots_of --set-string runWorker.buildConcurrency=03 --set-string 'runWorker.reviewConcurrency= +4 ')"
    if [ "$got" = 3/4 ]; then
        pass "a slot number in another form the worker takes is rendered in decimal form"
    else
        fail "the slots 03 and +4 are rendered as '$got' (builds/reviews), expected 3/4"
    fi
    # A values file's number is a float to the template, which prints a large one as 1e+06. No quota has room for it.
    file="$(mktemp)"
    printf 'runWorker:\n  buildConcurrency: 1000000\n' > "$file"
    too_small "a quota for a million build slots" 'for 2 review slots (runWorker.reviewConcurrency), 1000000 build slots' -f "$file"
    printf 'runWorker:\n  buildConcurrency: 1.5\n' > "$file"
    too_small "a build slot number of 1.5 in a values file" 'runWorker.buildConcurrency is "1.5"' -f "$file"
    rm -f "$file"
    for name in SMALLRYE_MESSAGING_WORKER_BUILD_RUNS_MAX_CONCURRENCY smallrye.messaging.worker.build-runs.max-concurrency \
        _PROD_SMALLRYE_MESSAGING_WORKER_BUILD_RUNS_MAX_CONCURRENCY SPIRE_RUN_BUILD_CONCURRENCY \
        _PROD_SPIRE_RUN_BUILD_CONCURRENCY %prod.smallrye.messaging.worker.build-runs.max-concurrency; do
        too_small "$name in extraEnv" "sets $name. Set runWorker.buildConcurrency instead" \
            --set-string "runWorker.extraEnv[0].name=$name" --set-string runWorker.extraEnv[0].value=9
    done
    for name in SMALLRYE_MESSAGING_WORKER_REVIEW_RUNS_MAX_CONCURRENCY SPIRE_RUN_REVIEW_CONCURRENCY \
        _PROD_SMALLRYE_MESSAGING_WORKER_REVIEW_RUNS_MAX_CONCURRENCY _PROD_SPIRE_RUN_REVIEW_CONCURRENCY; do
        too_small "$name in extraEnv" "sets $name. Set runWorker.reviewConcurrency instead" \
            --set-string "runWorker.extraEnv[0].name=$name" --set-string runWorker.extraEnv[0].value=9
    done
    # The other numbers of the sum, and what decides that it counts twice, as <name>=<the chart value to use>.
    for value in SPIRE_RUN_BUILD_LANE=buildLane SPIRE_RUN_K8S_REQUEST_CPU=runs.requests.cpu \
        SPIRE_RUN_K8S_REQUEST_MEMORY=runs.requests.memory SPIRE_RUN_K8S_DISK_SIZE=runs.disk.size \
        SPIRE_RUN_DRAIN_SECONDS=drainSeconds; do
        name="_PROD_${value%%=*}"
        too_small "$name in extraEnv" "sets $name. Set runWorker.${value#*=} instead" \
            --set-string "runWorker.extraEnv[0].name=$name" --set-string runWorker.extraEnv[0].value=9
    done
    quota "${WIDE_QUOTA[@]}"
    for value in 0 -1 1.5 two 2147483648; do
        too_small "a build slot number of $value" \
            "runWorker.buildConcurrency is \"$value\"; it must be a whole number of at least 1" \
            "${QUOTA_ARGS[@]}" --set runWorker.buildConcurrency="$value"
    done
    too_small "a review slot number of 0" 'runWorker.reviewConcurrency is "0"; it must be a whole number of at least 1' \
        --set runWorker.reviewConcurrency=0
    too_small "a build slot number of 0 with the build lane off" 'runWorker.buildConcurrency is "0"' \
        --set-string runWorker.buildLane=off --set runWorker.buildConcurrency=0
}

# How many run workers the Deployment asks for, rendered with these values and the wide quota.
replicas_of() {   # replicas_of <helm args...>
    local out
    quota "${WIDE_QUOTA[@]}"
    out="$(run_on "${QUOTA_ARGS[@]}" "$@")" || { printf 'refused: %s' "$(printf '%s\n' "$out" | tail -1)"; return; }
    deployment "$out" spire-run-worker | sed -n 's/^  replicas: //p'
}

has_replicas() {   # has_replicas <expected> <what they are set with> <helm args...>
    local want="$1" what="$2" got
    shift 2
    got="$(replicas_of "$@")"
    if [ "$got" = "$want" ]; then pass "$what: replicas is $want"; else fail "$what: replicas is '$got', expected $want"; fi
}

# The number of run workers: every form that is taken or refused, and its limit, the partitions that the pod is told.
check_run_replicas() {
    local value file most
    has_replicas 1 "the default"
    has_replicas 2 "a value of 2" --set runWorker.replicas=2
    # helm upgrade --reuse-values: the older chart's values have no such key. A null removes it, as there.
    has_replicas 1 "a missing value" --set runWorker.replicas=null
    file="$(mktemp)"
    printf 'runWorker:\n  replicas: 2\n' > "$file"
    has_replicas 2 "a value in a file" -f "$file"
    rm -f "$file"
    quota "${WIDE_QUOTA[@]}"
    for value in 0 -1 1.5 two; do
        too_small "a replica number of $value" "runWorker.replicas is \"$value\"; it must be a whole number from 1 to" \
            "${QUOTA_ARGS[@]}" --set runWorker.replicas="$value"
    done
    most="$(env_value "$(run_on)" spire-run-worker SPIRE_RUN_TOPIC_PARTITIONS)"
    case "$most" in ''|*[!0-9]*) fail "the partitions are '$most', so the limit of replicas cannot be checked"; return ;; esac
    has_replicas "$most" "one for each partition" --set runWorker.replicas="$most"
    quota "${WIDE_QUOTA[@]}"
    too_small "one replica more than the partitions" "from 1 to $most" "${QUOTA_ARGS[@]}" --set runWorker.replicas=$((most + 1))
    # Without a profile the variable is one that the container already has.
    too_small "the partitions in extraEnv for a profile" "The chart fixes it at $most" \
        --set runWorker.extraEnv[0].name=_PROD_SPIRE_RUN_TOPIC_PARTITIONS --set-string runWorker.extraEnv[0].value=99
    check_run_spread "$(deployment "$(run_on)" spire-run-worker)"
    check_run_budget "$(object "$(run_on)" PodDisruptionBudget spire-run-worker)"
}

check_run_budget() {   # check_run_budget <PodDisruptionBudget text>
    has_line "$1" '  maxUnavailable: 1' "the disruption budget lets one run worker be missing, and the only one too"
    has_line "$1" '  unhealthyPodEvictionPolicy: AlwaysAllow' "a run worker that is not ready blocks no node drain"
    has_line "$1" '      app.kubernetes.io/component: run-worker' "the disruption budget counts the run workers"
}

check_run_spread() {   # check_run_spread <deployment text>
    has_line "$1" '          topologyKey: kubernetes.io/hostname' "the run workers are spread over the nodes"
    has_line "$1" '          whenUnsatisfiable: ScheduleAnyway' "a run worker starts although it cannot be spread"
    has_line "$1" '          matchLabelKeys: [pod-template-hash]' "the pods of an older version do not count for the spread"
    has_line "$1" '              app.kubernetes.io/component: run-worker' "the spread counts the run workers"
}

# The smallest quota for two run workers with the default slots: 12 units of 3 pods, a sign-in and one self-check.
TWO_WORKERS_QUOTA=(pods=41 requests.cpu=5900m requests.memory=17408Mi limits.cpu=57500m limits.memory=64256Mi
    persistentvolumeclaims=8 requests.storage=16384Mi)

check_run_replicas_quota() {
    local pair key smallest less two=(--set runWorker.replicas=2)
    quota "${TWO_WORKERS_QUOTA[@]}"
    fits "the smallest quota for two run workers" "${QUOTA_ARGS[@]}" "${two[@]}"
    for pair in "${TWO_WORKERS_QUOTA[@]}"; do
        key="${pair%%=*}"
        smallest="${pair#*=}"
        less="$(($(amount "$key" "$smallest") - 1))$(printf '%s' "$smallest" | tr -d '0-9')"
        quota "${TWO_WORKERS_QUOTA[@]}" "$key=$less"
        too_small "a quota for two run workers with $key $less" "quota.$key is $less and must be at least $smallest" \
            "${QUOTA_ARGS[@]}" "${two[@]}"
    done
    quota pods=40
    too_small "a quota too small for two run workers" 'for each of the 2 run workers (runWorker.replicas)' "${QUOTA_ARGS[@]}" "${two[@]}"
    # Only for one run worker does no drain need less.
    too_small "a quota with a drain for two run workers" 'beside the new one (runWorker.drainSeconds)' "${QUOTA_ARGS[@]}" "${two[@]}"
    quota pods=22
    too_small "a quota with a drain for one run worker" '(runWorker.drainSeconds; 0 switches that off)' "${QUOTA_ARGS[@]}"
    # With no drain too: a run worker that a deploy stops leaves its pods, and the deploy does not wait until they are gone.
    check_run_replicas_no_drain "${two[@]}" --set runWorker.drainSeconds=0
}

check_run_replicas_no_drain() {   # check_run_replicas_no_drain <helm args...>
    local pair key smallest less
    quota "${TWO_WORKERS_QUOTA[@]}"
    fits "the smallest quota for two run workers without a drain" "${QUOTA_ARGS[@]}" "$@"
    for pair in "${TWO_WORKERS_QUOTA[@]}"; do
        key="${pair%%=*}"
        smallest="${pair#*=}"
        less="$(($(amount "$key" "$smallest") - 1))$(printf '%s' "$smallest" | tr -d '0-9')"
        quota "${TWO_WORKERS_QUOTA[@]}" "$key=$less"
        too_small "a quota without a drain for two run workers with $key $less" "quota.$key is $less and must be at least $smallest" \
            "${QUOTA_ARGS[@]}" "$@"
    done
    quota pods=40
    too_small "a quota without a drain that is too small" 'because a run worker that a deploy stops leaves its pods for some minutes' "${QUOTA_ARGS[@]}" "$@"
}

# The guide's quota for one run worker without a drain whose deploy comes while work runs: what a drain needs.
check_run_no_drain_guide() {
    local pair size=()
    for pair in "${SMALLEST_QUOTA[@]}"; do size+=("${pair#*=}"); done
    size[6]="$(($(amount requests.storage "${size[6]}") / 1024))Gi"
    pair="${size[0]} pods, ${size[1]} and ${size[2]} of requests, ${size[3]} and ${size[4]} of limits, ${size[5]} claims and ${size[6]} of storage."
    if guide_part | matches -F -- "$pair"; then
        pass "the guide names the quota for a deploy without a drain while work runs"
    else
        fail "the guide does not name the quota for a deploy without a drain while work runs: $pair"
    fi
}

# The guide's table for one more run worker, held to the chart: the first number is what one more really needs, and with the
# chart's default quota it makes the quota of the example.
check_run_replicas_guide() {
    local part example default two i key need more now then row
    part="$(part_of_guide "Several run workers")"
    example="$(mktemp)"
    printf '%s\n' "$part" | yaml_blocks > "$example"
    if ! matches -E '^  replicas: 2$' "$example"; then
        fail "the guide's example for two run workers has no replicas: 2 (this check would be vacuous)"
        rm -f "$example"
        return
    fi
    fits "the guide's example for two run workers" -f "$example"
    default="$(object "$(run_on)" ResourceQuota spire-run-units)"
    two="$(object "$(run_on -f "$example")" ResourceQuota spire-run-units)"
    rm -f "$example"
    for i in "${!SMALLEST_QUOTA[@]}"; do
        key="${SMALLEST_QUOTA[$i]%%=*}"
        need=$(($(amount "$key" "${TWO_WORKERS_QUOTA[$i]#*=}") - $(amount "$key" "${SMALLEST_QUOTA[$i]#*=}")))
        now="$(printf '%s\n' "$default" | sed -n "s/^    $key: \"\(.*\)\"\$/\1/p")"
        row="$(printf '%s\n' "$part" | awk -F'|' -v key=" \`$key\` " '
            $2 == key { gsub(/^ +| +$/, "", $3); gsub(/^ +| +$/, "", $4); print $3 "|" $4 }')"
        IFS='|' read -r more then <<< "$row"
        if ! is_quantity "$key" "$more" || ! is_quantity "$key" "$then" || ! is_quantity "$key" "$now"; then
            fail "the guide's row of $key for one more run worker cannot be read: '$row', with '$now' by default"
        elif [ "$(amount "$key" "$more")" = "$need" ] && printf '%s\n' "$two" | matches -Fx "    $key: \"$then\"" \
            && [ $(($(amount "$key" "$now") + need)) = "$(amount "$key" "$then")" ]; then
            pass "one more run worker needs $more of $key, and two have $then in the guide's example"
        else
            fail "the guide's $key for one more run worker ($more more, $then for two) is not what the chart needs, its default and its example"
        fi
    done
}

# One part of the guide, from its heading to the next. The self-test names a copy of the guide in GUIDE.
part_of_guide() {   # part_of_guide <heading>
    tr -d '\r' < "${GUIDE:-$REPO/deploy/README.md}" | awk -v heading="### $1" '/^### /{ on = ($0 == heading) } on'
}

guide_part() { part_of_guide "Several builds at a time"; }

yaml_blocks() { awk '/^```yaml$/ { on = 1; next } /^```$/ { on = 0 } on'; }

# The other quotas that an operator may copy: the values for Java builds, and each --set of one key.
check_run_quota_examples() {
    local example chart="${RENDER_CHART:-$CHART}" file cpu
    example="$(mktemp)"
    part_of_guide "Builds that compile Java" | yaml_blocks > "$example"
    if matches -E '^    limits: ' "$example" && matches -E '^      limits\.cpu: ' "$example"; then
        fits "the guide's example for Java builds" -f "$example"
    else
        fail "the guide's example for Java builds has no limits or no quota (this check would be vacuous)"
    fi
    rm -f "$example"
    for file in "${GUIDE:-$REPO/deploy/README.md}" "$chart/values.yaml" "$chart/templates/run-namespace.yaml"; do
        cpu="$(sed -n "s/.*--set 'runWorker\.runs\.quota\.limits\\\\*\.cpu=\([0-9][0-9]*\)'.*/\1/p" "$file")"
        if [ -z "$cpu" ]; then
            fail "no --set example of limits.cpu could be read from ${file##*/} (this check would be vacuous)"
            continue
        fi
        quota limits.cpu="$cpu"
        fits "the --set example of limits.cpu in ${file##*/}" "${QUOTA_ARGS[@]}"
    done
}

# Whether a cell of the guide is a quantity of its key: a count, CPU as 2 or 500m, memory and storage as 512Mi or 5Gi. Every
# cell must pass here before it reaches arithmetic: Bash runs a command that hides in an array subscript there.
is_quantity() {   # is_quantity <quota key> <text>
    local number='(0|[1-9][0-9]{0,8})' form
    case "$1" in
        pods|persistentvolumeclaims) form="^$number\$" ;;
        *.cpu) form="^${number}m?\$" ;;
        *) form="^$number(Mi|Gi)\$" ;;
    esac
    [[ "$2" =~ $form ]]
}

# A quantity as a whole number of pods, claims, millicores or Mi. Only for text that is_quantity took.
amount() {   # amount <quota key> <quantity>
    case "$1:$2" in
        *:*Gi) echo $((${2%Gi} * 1024)) ;;
        *:*Mi) echo "${2%Mi}" ;;
        *cpu:*m) echo "${2%m}" ;;
        *cpu:*) echo $(($2 * 1000)) ;;
        *) echo "$2" ;;
    esac
}

# The guide's table and example, held to the chart: the first number column is what one more build slot really needs, the
# second is the chart's default quota, and the third is their sum and the quota of the example. The slot numbers that the
# guide names are the chart's default ones and the example's.
check_run_quota_guide() {
    local example default two pair key need more now then unit cell part rows=0 row="" slots=()
    local -a enough=() short=()
    example="$(mktemp)"
    guide_part | yaml_blocks > "$example"
    part="$(guide_part)"
    default="$(run_on)"
    two="$(run_on -f "$example")"
    for row in "$default" "$two"; do
        slots+=("$(env_value "$row" spire-run-worker SPIRE_RUN_REVIEW_CONCURRENCY)" \
            "$(env_value "$row" spire-run-worker SPIRE_RUN_BUILD_CONCURRENCY)")
    done
    for row in "| Quota key | Add for one more build slot | Default (${slots[0]} reviews, ${slots[1]} build) | For ${slots[2]} reviews, ${slots[3]} builds |" \
        "| Docker (\`deploy/.env\`) | \`SPIRE_RUN_BUILD_CONCURRENCY\` (${slots[1]}) | \`SPIRE_RUN_REVIEW_CONCURRENCY\` (${slots[0]}) |" \
        "| Kubernetes (chart value) | \`runWorker.buildConcurrency\` (${slots[1]}) | \`runWorker.reviewConcurrency\` (${slots[0]}) |"; do
        if printf '%s\n' "$part" | matches -Fx -- "$row"; then
            pass "the guide has the chart's slot numbers: $row"
        else
            fail "the guide's slot numbers are not the chart's and the example's; expected the row: $row"
        fi
    done
    default="$(object "$default" ResourceQuota spire-run-units)"
    two="$(object "$two" ResourceQuota spire-run-units)"
    for pair in "${SMALLEST_QUOTA[@]}"; do
        key="${pair%%=*}"
        need="$(amount "$key" "${pair#*=}")"
        unit="$(printf '%s' "${pair#*=}" | tr -d '0-9')"
        row="$(printf '%s\n' "$part" | awk -F'|' -v key=" \`$key\` " '
            $2 == key { split($3, a, " "); gsub(/^ +| +$/, "", $4); gsub(/^ +| +$/, "", $5); print a[1] "|" $4 "|" $5 }')"
        [ -n "$row" ] || { fail "the guide's table has no row for $key"; continue; }
        IFS='|' read -r more now then <<< "$row"
        for cell in "$more" "$now" "$then"; do
            is_quantity "$key" "$cell" && continue
            fail "the guide's $key has a cell that is not a quantity of it: $cell"
            continue 2
        done
        rows=$((rows + 1))
        if printf '%s\n' "$default" | matches -Fx "    $key: \"$now\"" && printf '%s\n' "$two" | matches -Fx "    $key: \"$then\"" \
            && [ $(($(amount "$key" "$now") + $(amount "$key" "$more"))) = "$(amount "$key" "$then")" ]; then
            pass "the guide's $key is $now by default and $then in its example for two builds, $more more"
        else
            fail "the guide's $key ($more more, $now by default, $then for two builds) is not the chart's default, its example and their sum"
        fi
        enough+=("$key=$((need + $(amount "$key" "$more")))$unit")
        short+=("$key=$((need + $(amount "$key" "$more") - 1))$unit")
    done
    rm -f "$example"
    [ "$rows" = "${#SMALLEST_QUOTA[@]}" ] || return
    quota "${enough[@]}"
    fits "the smallest quota and the guide's room for one more build slot" "${QUOTA_ARGS[@]}" --set runWorker.buildConcurrency=2
    for pair in "${short[@]}"; do
        quota "${enough[@]}" "$pair"
        too_small "the guide's room for one more build slot less one step of ${pair%%=*}" "quota.${pair%%=*} is" \
            "${QUOTA_ARGS[@]}" --set runWorker.buildConcurrency=2
    done
}

# Quotas that hold every slot, each as small as it can be.
check_run_quota_fits() {
    quota "${SMALLEST_QUOTA[@]}"
    fits "the smallest quota for the default slots" "${QUOTA_ARGS[@]}"
    # No build slot counts with the build lane off, however many are set: 2 units, twice, a sign-in and a
    # self-check, and no claim.
    quota pods=17 requests.cpu=2300m requests.memory=6400Mi limits.cpu=21500m limits.memory=22784Mi \
        persistentvolumeclaims=0 requests.storage=0Gi
    fits "a quota for the reviews alone with the build lane off" "${QUOTA_ARGS[@]}" \
        --set-string runWorker.buildLane=off --set runWorker.buildConcurrency=9
    # The clone sets the least a unit pod requests, and the agent's limits the most.
    quota requests.cpu=2750m requests.memory=3328Mi
    fits "the smallest requests for a small agent" "${QUOTA_ARGS[@]}" \
        --set runWorker.runs.requests.cpu=100m --set runWorker.runs.requests.memory=64Mi
    quota requests.cpu=14450m requests.memory=27584Mi
    fits "the smallest requests for an agent that asks for more than its limits" "${QUOTA_ARGS[@]}" \
        --set-string runWorker.runs.requests.cpu=4 --set runWorker.runs.requests.memory=8Gi
    # A big run disk counts twice, for a build that starts from an earlier one; beside a small one a check's 2Gi is more.
    quota requests.storage=20Gi
    fits "the smallest storage for a 5Gi run disk" "${QUOTA_ARGS[@]}" --set runWorker.runs.disk.size=5Gi
    quota requests.storage=6Gi
    fits "the smallest storage for a 1Gi run disk" "${QUOTA_ARGS[@]}" --set runWorker.runs.disk.size=1Gi
    quota requests.cpu=0.5 limits.memory=1G
    fits "a quota in a form the template does not read" "${QUOTA_ARGS[@]}"
    # Too small when the form is read, so only the skip lets these through.
    quota requests.cpu=100m
    fits "any CPU quota beside an agent request the template does not read" "${QUOTA_ARGS[@]}" \
        --set-string runWorker.runs.requests.cpu=0.25
    quota requests.storage=1Gi
    fits "any storage quota beside a run disk the template does not read" "${QUOTA_ARGS[@]}" \
        --set runWorker.runs.disk.size=1.5Gi
}

# The limits of one agent: they reach the run worker as whole numbers, and the quota counts them for every slot.
check_agent_limits() {
    local got
    quota "${WIDE_QUOTA[@]}"
    got="$(agent_limits)"
    if [ "$got" = 2000/4096 ]; then
        pass "an agent has 2000 millicores and 4096 Mi by default"
    else
        fail "the default limits of an agent are '$got' (millicores/Mi), expected 2000/4096"
    fi
    got="$(agent_limits --set-string runWorker.runs.limits.cpu=4 --set runWorker.runs.limits.memory=8Gi)"
    if [ "$got" = 4000/8192 ]; then
        pass "runs.limits reaches the run worker"
    else
        fail "the set limits of an agent are '$got' (millicores/Mi), expected 4000/8192"
    fi
    # helm upgrade --reuse-values: the older chart's values have no such key. A null removes it, as there.
    got="$(agent_limits --set runWorker.runs.limits=null)"
    if [ "$got" = 2000/4096 ]; then
        pass "missing limits are the default ones"
    else
        fail "missing limits are '$got' (millicores/Mi), expected 2000/4096"
    fi
    quota "${WIDE_QUOTA[@]}"
    too_small "an agent limit in a form the quota cannot count" 'runWorker.runs.limits.cpu is "0.5"' \
        "${QUOTA_ARGS[@]}" --set-string runWorker.runs.limits.cpu=0.5
    too_small "an agent memory under the least" 'runWorker.runs.limits.memory is "1023Mi"' \
        "${QUOTA_ARGS[@]}" --set runWorker.runs.limits.memory=1023Mi
    too_small "an agent limit in extraEnv" 'sets SPIRE_RUN_AGENT_MEMORY_MIB. Set runWorker.runs.limits.memory instead' \
        --set runWorker.extraEnv[0].name=SPIRE_RUN_AGENT_MEMORY_MIB --set-string runWorker.extraEnv[0].value=8192
    # 6 units, each with 2 CPUs and 4 GiB more than the smallest quota counts.
    quota limits.cpu=42499m limits.memory=57728Mi
    too_small "a quota under the CPUs of larger agents" 'limits.cpu is 42499m and must be at least 42500m' \
        "${QUOTA_ARGS[@]}" --set-string runWorker.runs.limits.cpu=4 --set runWorker.runs.limits.memory=8Gi
    quota limits.cpu=42500m limits.memory=57727Mi
    too_small "a quota under the memory of larger agents" 'limits.memory is 57727Mi and must be at least 57728Mi' \
        "${QUOTA_ARGS[@]}" --set-string runWorker.runs.limits.cpu=4 --set runWorker.runs.limits.memory=8Gi
    quota limits.cpu=42500m limits.memory=57728Mi
    fits "the smallest quota for larger agents" \
        "${QUOTA_ARGS[@]}" --set-string runWorker.runs.limits.cpu=4 --set runWorker.runs.limits.memory=8Gi
}

agent_limits() {   # agent_limits <helm args...>
    local out
    out="$(run_on "${QUOTA_ARGS[@]}" "$@")" || { printf 'refused: %s' "$(printf '%s\n' "$out" | tail -1)"; return; }
    printf '%s/%s' "$(env_value "$out" spire-run-worker SPIRE_RUN_AGENT_CPU_MILLIS)" \
        "$(env_value "$out" spire-run-worker SPIRE_RUN_AGENT_MEMORY_MIB)"
}

# The agent images with a toolchain: one string in the orchestrator's pod template. It is the value and not a reference to
# the ConfigMap, because only a changed pod template restarts the pod.
toolchains_of() {   # toolchains_of <rendered>
    env_value "$1" spire-orchestrator SPIRE_FACTORY_TOOLCHAIN_IMAGES
}

check_toolchain_images() {
    local out got
    out="$(run_on --set image.tag=1.2.3)"
    got="$(toolchains_of "$out")"
    if [ "$got" = 'codex/java25=ghcr.io/artyomsv/spire-agent-codex-java25:1.2.3' ]; then
        pass "with the run worker a toolchain image with no value is the registry's at the chart's tag"
    else
        fail "the toolchain images are '$got' with the run worker on, expected the registry's image at 1.2.3 on the orchestrator"
    fi
    absent "$out" spire-run-worker SPIRE_FACTORY_TOOLCHAIN_IMAGES
    got="$(toolchains_of "$(run_on --set factory.toolchainImages.codex.java25=null \
        --set factory.toolchainImages.test-harness.test-x=TEST-registry/test-agent:1)")"
    if [ "$got" = 'test_harness/test-x=TEST-registry/test-agent:1' ]; then
        pass "a toolchain image that is set is listed, and a null one is not"
    else
        fail "the set toolchain image is '$got', expected test_harness/test-x alone"
    fi
    got="$(toolchains_of "$(run_on --set factory.agentImages.codex=null)")"
    if [ -z "$got" ]; then
        pass "a harness with no agent image offers no toolchain image"
    else
        fail "a toolchain image is '$got' for a harness that was taken out"
    fi
    # Helm drops a null for a key of the chart's values.yaml only. These names are the operator's own, so the null reaches the template.
    if out="$(run_on --set factory.toolchainImages.codex.java25=null --set factory.toolchainImages.codex.test-x=null)" \
        && [ -z "$(toolchains_of "$out")" ]; then
        pass "a toolchain image of the operator's own that is null is not listed"
    else
        fail "the toolchain images are '$(toolchains_of "$out")' with every name null"
    fi
    if out="$(run_on --set factory.toolchainImages.codex.java25=null --set factory.agentImages.test-harness=null \
        --set factory.toolchainImages.test-harness.test-x=)" && [ -z "$(toolchains_of "$out")" ]; then
        pass "a harness of the operator's own that is null offers no toolchain image"
    else
        fail "a toolchain image is '$(toolchains_of "$out")' for an added harness that is null"
    fi
    if printf '%s\n' "$out" | matches SPIRE_FACTORY_AGENT_IMAGE_TEST_HARNESS; then
        fail "an agent image of the operator's own is rendered although it is null"
    else
        pass "an agent image of the operator's own that is null renders nothing"
    fi
    local pair
    for pair in "test-harness test_harness" "test_harness test-harness"; do
        got="$(toolchains_of "$(run_on --set image.tag=1.2.3 --set factory.toolchainImages.codex.java25=null \
            --set "factory.agentImages.${pair% *}=TEST-registry/test-agent:1" --set "factory.toolchainImages.${pair#* }.test-x=")")"
        if [ "$got" = 'test_harness/test-x=ghcr.io/artyomsv/spire-agent-test-harness-test-x:1.2.3' ]; then
            pass "the harness of a toolchain image is found with the two spellings $pair"
        else
            fail "the toolchain image is '$got' with the two spellings $pair, expected the registry's for test_harness"
        fi
    done
    if render values-simple.yaml --namespace "$RELEASE_NS" | matches SPIRE_FACTORY_TOOLCHAIN_IMAGES; then
        fail "a toolchain image is rendered with the run worker off and no value set"
    else
        pass "without the run worker a toolchain image with no value renders nothing"
    fi
    too_small "a toolchain name the orchestrator cannot read" 'factory.toolchainImages.codex.TEST_x is not a usable name' \
        --set factory.toolchainImages.codex.TEST_x=TEST-registry/test-agent:1
    too_small "a toolchain image that holds two" 'factory.toolchainImages.codex.test-x is not one image reference' \
        --set-string 'factory.toolchainImages.codex.test-x=TEST-registry/a:1\,TEST-registry/b:1'
    out="$(run_on --set-string 'factory.toolchainImages.codex.test-x=TEST-user:TEST-secret@TEST-registry/a:1\,b')"
    if printf '%s' "$out" | matches 'TEST-secret'; then
        fail "a refused toolchain image is printed with what it holds"
    else
        pass "a refused toolchain image is named by its path only"
    fi
    too_small "one toolchain image under two spellings of its harness" 'are the same agent image name' \
        --set factory.toolchainImages.Codex.java25=TEST-registry/test-agent:1
    # The chart's own images at latest, and every unit image that the install uses at a version.
    if out="$(run_on --set image.tag=latest --set factory.agentImages.codex=TEST-registry/test-agent:1 \
        --set runWorker.images.publisher=TEST-registry/test-publisher:1 --set runWorker.images.modelProxy=TEST-registry/test-model:1 \
        --set runWorker.images.egressProxy=TEST-registry/test-egress:1)" && [ -z "$(toolchains_of "$out")" ]; then
        pass "a toolchain image nobody asked for does not stop an install at the tag latest"
    else
        fail "an install at the tag latest is stopped by a toolchain image nobody asked for: $(printf '%s\n' "$out" | tail -1)"
    fi
}

# A quota one step too small is refused, and the message names the key and the smallest value that fits.
check_run_quota_refuses() {
    local step key rest
    for step in "${ONE_STEP_SMALLER[@]}"; do
        key="${step%%=*}"
        rest="${step#*=}"
        quota "$key=${rest%%=*}"
        too_small "a quota with $key ${rest%%=*}" \
            "runWorker.runs.quota.$key is ${rest%%=*} and must be at least ${rest#*=}" "${QUOTA_ARGS[@]}"
    done
    quota requests.cpu=2749m requests.memory=3327Mi
    too_small "a quota under the clone's requests" 'requests.cpu is 2749m and must be at least 2750m; ' "${QUOTA_ARGS[@]}" \
        --set runWorker.runs.requests.cpu=100m --set runWorker.runs.requests.memory=64Mi
    too_small "a quota under the clone's memory" 'requests.memory is 3327Mi and must be at least 3328Mi' "${QUOTA_ARGS[@]}" \
        --set runWorker.runs.requests.cpu=100m --set runWorker.runs.requests.memory=64Mi
    # A build slot more counts one unit, two claims and two disks more, all of them twice.
    quota "${WIDE_QUOTA[@]}" pods=28 persistentvolumeclaims=7 requests.storage=15Gi
    too_small "the pods of two build slots" 'quota.pods is 28 and must be at least 29' \
        "${QUOTA_ARGS[@]}" --set runWorker.buildConcurrency=2
    too_small "the claims of two build slots" 'quota.persistentvolumeclaims is 7 and must be at least 8' \
        "${QUOTA_ARGS[@]}" --set runWorker.buildConcurrency=2
    too_small "the disks of two build slots" 'quota.requests.storage is 15Gi and must be at least 16384Mi' \
        "${QUOTA_ARGS[@]}" --set runWorker.buildConcurrency=2
    quota requests.storage=20479Mi
    too_small "the storage for a 5Gi run disk" 'requests.storage is 20479Mi and must be at least 20480Mi' \
        "${QUOTA_ARGS[@]}" --set runWorker.runs.disk.size=5Gi
    quota requests.storage=6143Mi
    too_small "the storage for a 1Gi run disk" 'requests.storage is 6143Mi and must be at least 6144Mi' \
        "${QUOTA_ARGS[@]}" --set runWorker.runs.disk.size=1Gi
    quota pods=16
    too_small "a quota too small for the reviews with the build lane off" 'quota.pods is 16 and must be at least 17' \
        "${QUOTA_ARGS[@]}" --set-string runWorker.buildLane=off
}

check_run_images_edge() { check_run_images "$1" edge; }

check_run_worker() {
    local out cm orch
    check_run_off

    out="$(run_on)"
    if printf '%s' "$out" | matches '^Error'; then
        fail "the run worker does not render: $(printf '%s' "$out" | grep Error | head -2)"
        return
    fi
    check_run_rbac "$out"
    check_run_namespace "$out"
    check_run_worker_pod "$out"
    check_run_drain "$out"
    check_run_short_drain
    check_run_no_drain
    check_run_slots
    check_run_quota_fits
    check_run_quota_refuses
    check_agent_limits
    check_toolchain_images
    check_run_quota_guide
    check_run_quota_examples
    check_run_replicas
    check_run_replicas_quota
    check_run_replicas_guide
    check_run_no_drain_guide
    # A raised timeout with a startupSeconds raised to match passes: the check reads both from the render.
    check_run_worker_pod "$(run_on --set runWorker.extraEnv[0].name=SPIRE_RUN_K8S_UNIT_START_TIMEOUT \
        --set-string runWorker.extraEnv[0].value=10m --set runWorker.startupSeconds=780)"
    present "$out" spire-run-worker 'name: SPIRE_RUN_POD_IP'
    present "$out" spire-run-worker 'fieldPath: status.podIP'
    present "$out" spire-run-worker 'fieldPath: metadata.namespace'
    present "$out" spire-run-worker 'serviceAccountName: spire-run-worker'
    present "$out" spire-run-worker 'name: seal-canary'
    present "$out" spire-run-worker 'value: "34084"'
    present "$out" spire-run-worker 'value: kubernetes'
    present "$out" spire-run-worker "value: \"$RUN_NS\""
    present "$out" spire-run-worker 'value: "k8s-app=kube-dns"'
    present "$out" spire-run-worker SPIRE_ENCRYPTION_KEYSET
    absent  "$out" spire-gateway    SPIRE_RUN_RUNTIME
    absent  "$out" spire-worker     SPIRE_RUN_RUNTIME
    expect_ref "$out" spire-run-worker SPIRE_OIDC_CLIENT_SECRET TEST-spire-secrets/SPIRE_OIDC_RUN_WORKER_SECRET
    expect_ref "$out" spire-run-worker QUARKUS_DATASOURCE_PASSWORD TEST-spire-secrets/POSTGRES_PASSWORD
    check_run_images "$out" edge

    # The images follow the chart's version, not a literal: rendered from a copy whose appVersion is a
    # TEST- value.
    local copy
    copy="$(mktemp -d)"
    cp -R "$CHART" "$copy/spire"
    sed -i.bak 's/^appVersion:.*/appVersion: "TEST-appversion"/' "$copy/spire/Chart.yaml"
    out="$(RENDER_CHART="$copy/spire" run_on)"
    check_run_images "$out" TEST-appversion
    rm -rf "$copy"

    # A pinned digest and a tag of the operator's own render; the refusals are in self_test.
    out="$(run_on --set runWorker.images.publisher=TEST-registry:5000/spire-publisher@sha256:0000000000000000000000000000000000000000000000000000000000000000 \
        --set runWorker.images.modelProxy=TEST-registry:5000/spire-model-proxy:1.2.3)"
    if printf '%s' "$out" | matches '^Error'; then
        fail "a digest and a version tag, behind a registry port, were refused: $(printf '%s' "$out" | grep Error | head -1)"
    else
        pass "a digest and a version tag are accepted as unit images"
    fi

    # A publisher pod needs longer than a running publisher container, so the chart raises the permit's lifetime with
    # its own run worker, and leaves the orchestrator's default alone without it.
    got="$(env_value "$(run_on)" spire-orchestrator SPIRE_WORK_PUBLICATION_PERMIT_SECONDS)"
    if [ "$got" = 300 ]; then
        pass "with the chart's run worker the publication permit lasts 300 s"
    else
        fail "SPIRE_WORK_PUBLICATION_PERMIT_SECONDS is '$got' with the run worker on, expected 300"
    fi
    got="$(env_value "$(run_on --set factory.publicationPermitSeconds=900)" spire-orchestrator SPIRE_WORK_PUBLICATION_PERMIT_SECONDS)"
    if [ "$got" = 900 ]; then
        pass "factory.publicationPermitSeconds wins over the chart's 300"
    else
        fail "SPIRE_WORK_PUBLICATION_PERMIT_SECONDS is '$got', expected the 900 that was set"
    fi
    absent "$(render values-simple.yaml --namespace "$RELEASE_NS")" spire-orchestrator SPIRE_WORK_PUBLICATION_PERMIT_SECONDS

    # A run's hold on a build slot: the orchestrator has the default, so the chart renders only a value that was set.
    got="$(env_value "$(run_on --set factory.slotHoldLimit=2h)" spire-orchestrator SPIRE_FACTORY_SLOT_HOLD_LIMIT)"
    if [ "$got" = 2h ]; then
        pass "factory.slotHoldLimit reaches the orchestrator"
    else
        fail "SPIRE_FACTORY_SLOT_HOLD_LIMIT is '$got', expected the 2h that was set"
    fi
    absent "$(run_on)" spire-orchestrator SPIRE_FACTORY_SLOT_HOLD_LIMIT
    absent "$(run_on --set factory.slotHoldLimit=null)" spire-orchestrator SPIRE_FACTORY_SLOT_HOLD_LIMIT

    # The wait for the host of a build: the same.
    got="$(env_value "$(run_on --set factory.hostWait=2h)" spire-orchestrator SPIRE_FACTORY_HOST_WAIT)"
    if [ "$got" = 2h ]; then
        pass "factory.hostWait reaches the orchestrator"
    else
        fail "SPIRE_FACTORY_HOST_WAIT is '$got', expected the 2h that was set"
    fi
    absent "$(run_on)" spire-orchestrator SPIRE_FACTORY_HOST_WAIT
    absent "$(run_on --set factory.hostWait=null)" spire-orchestrator SPIRE_FACTORY_HOST_WAIT

    # Agent images are a map rendered generically, on the orchestrator alone.
    out="$(run_on --set factory.agentImages.test-harness=TEST-registry/test-agent:1)"
    cm="$(object "$out" ConfigMap spire-config)"
    orch="$(deployment "$out" spire-orchestrator)"
    if printf '%s\n' "$cm" | matches -x '  SPIRE_FACTORY_AGENT_IMAGE_TEST_HARNESS: "TEST-registry/test-agent:1"' \
        && printf '%s\n' "$orch" | matches 'name: SPIRE_FACTORY_AGENT_IMAGE_TEST_HARNESS'; then
        pass "factory.agentImages reaches the ConfigMap and the orchestrator as SPIRE_FACTORY_AGENT_IMAGE_<NAME>"
    else
        fail "factory.agentImages did not render SPIRE_FACTORY_AGENT_IMAGE_TEST_HARNESS on the ConfigMap and the orchestrator"
    fi
    absent "$out" spire-run-worker SPIRE_FACTORY_AGENT_IMAGE

    # A name with no value: with the run worker, the registry's agent image at the chart's tag (the Kubernetes arm
    # refuses an image with no version, and the orchestrator's own default has none); without it, nothing.
    got="$(object "$(run_on --set image.tag=1.2.3)" ConfigMap spire-config | sed -n 's/^  SPIRE_FACTORY_AGENT_IMAGE_CODEX: //p')"
    if [ "$got" = '"ghcr.io/artyomsv/spire-agent-codex:1.2.3"' ]; then
        pass "with the run worker an agent image with no value is the registry's at the chart's tag"
    else
        fail "SPIRE_FACTORY_AGENT_IMAGE_CODEX is '$got' with the run worker on, expected the registry's image at 1.2.3"
    fi
    got="$(object "$(run_on --set factory.agentImages.codex=TEST-registry/test-agent:7)" ConfigMap spire-config | sed -n 's/^  SPIRE_FACTORY_AGENT_IMAGE_CODEX: //p')"
    if [ "$got" = '"TEST-registry/test-agent:7"' ]; then
        pass "an agent image that is set wins over the registry's"
    else
        fail "SPIRE_FACTORY_AGENT_IMAGE_CODEX is '$got', expected the image that was set"
    fi
    out="$(render values-simple.yaml --namespace "$RELEASE_NS")"
    if printf '%s' "$out" | matches 'SPIRE_FACTORY_AGENT_IMAGE'; then
        fail "an agent image is rendered with the run worker off and no value set"
    else
        pass "without the run worker an agent image with no value renders nothing"
    fi

    check_no_harness_names
}

# Renders a deliberately-broken shape and asserts the corresponding check catches it.
#
# Checks 1, 2, 5 and half of 6 are NEGATIVE: the value must be absent where it does not belong. A
# negative assertion passes trivially when a key is renamed or a grep looks in the wrong place, so
# without this a run reporting every check green is indistinguishable from a run whose greps matched
# nothing. Mutation verification, the same discipline every other guard in this repo carries.
self_test() {
    local broken=0
    local saved; saved="$(mktemp)"

    # Break 1: hand the gateway the master keyset.
    local out; out="$(render values-simple.yaml --set gateway.giveMasterKeyset=true)"
    if deployment "$out" spire-gateway | matches 'SPIRE_ENCRYPTION_KEYSET'; then
        pass "self-test: check 1 has something to catch (the broken shape renders)"
        FAILED=0
        absent "$out" spire-gateway SPIRE_ENCRYPTION_KEYSET >/dev/null 2>&1
        if [ "$FAILED" -ne 0 ]; then
            pass "self-test: check 1 catches the master keyset on the gateway"
        else
            fail "self-test: check 1 did NOT catch the master keyset on the gateway"
            broken=1
        fi
    else
        fail "self-test: gateway.giveMasterKeyset=true rendered nothing — check 1 may be untestable"
        broken=1
    fi

    # Break 1b: short upstream names and no volume ownership (check_first_install).
    local fcopy; fcopy="$(mktemp -d)"
    cp -R "$CHART" "$fcopy/spire"
    sed -i.bak -e 's/\.{{ \$suffix }}:8080/:8080/' -e '/fsGroup:/d' "$fcopy/spire/templates/ui.yaml" \
        "$fcopy/spire/templates/bundled-infra.yaml"
    FAILED=0; RENDER_CHART="$fcopy/spire" check_first_install >/dev/null 2>&1
    if [ "$FAILED" -ne 0 ]; then
        pass "self-test: short upstream names and a missing fsGroup are caught"
    else
        fail "self-test: short upstream names and a missing fsGroup were NOT caught"
        broken=1
    fi
    rm -rf "$fcopy"

    # Break 2: the nginx template loses /webhooks.
    cp "$NGINX" "$saved"
    grep -v 'location /webhooks' "$saved" > "$NGINX"
    FAILED=0; check_repo_config >/dev/null 2>&1
    if [ "$FAILED" -ne 0 ]; then
        pass "self-test: removing /webhooks fails the config checks"
    else
        fail "self-test: removing /webhooks was NOT caught"
        broken=1
    fi
    cp "$saved" "$NGINX"

    # Break 3: derive X-Forwarded-Proto from $scheme.
    cp "$NGINX" "$saved"
    printf '\n    proxy_set_header X-Forwarded-Proto $scheme;\n' >> "$NGINX"
    FAILED=0; check_repo_config >/dev/null 2>&1
    if [ "$FAILED" -ne 0 ]; then
        pass 'self-test: a $scheme-derived X-Forwarded-Proto is caught'
    else
        fail 'self-test: a $scheme-derived X-Forwarded-Proto was NOT caught'
        broken=1
    fi
    cp "$saved" "$NGINX"

    # Break 4: a location acquires a header of its own — the exact shape that shipped, since a
    # WebSocket location is where Upgrade wants to live. It must fail the SCOPE half, because the
    # server block's other five headers stop reaching that location the moment this one line exists.
    cp "$NGINX" "$saved"
    awk '{ print; if ($0 ~ /proxy_pass \$spire_worker;/) print "        proxy_set_header Upgrade $http_upgrade;" }' \
        "$saved" > "$NGINX"
    FAILED=0; check_repo_config >/dev/null 2>&1
    if [ "$FAILED" -ne 0 ]; then
        pass 'self-test: a location setting a header of its own is caught'
    else
        fail 'self-test: a location setting a header of its own was NOT caught'
        broken=1
    fi
    cp "$saved" "$NGINX"

    # Break 5: the server block keeps Host and loses X-Forwarded-Proto. The VALUE half must fail —
    # the previous form of this check tracked Host alone, so this regression passed it, and it
    # breaks only behind a TLS-terminating Ingress where a plaintext compose run stays green.
    cp "$NGINX" "$saved"
    grep -v 'proxy_set_header X-Forwarded-Proto' "$saved" > "$NGINX"
    FAILED=0; check_repo_config >/dev/null 2>&1
    if [ "$FAILED" -ne 0 ]; then
        pass 'self-test: dropping one of the four forwarded headers is caught'
    else
        fail 'self-test: dropping X-Forwarded-Proto was NOT caught'
        broken=1
    fi
    cp "$saved" "$NGINX"

    # Break 5b: the dashboard page loses its Cache-Control.
    cp "$NGINX" "$saved"
    grep -v 'add_header Cache-Control' "$saved" > "$NGINX"
    FAILED=0; check_repo_config >/dev/null 2>&1
    if [ "$FAILED" -ne 0 ]; then
        pass 'self-test: a dashboard page without Cache-Control is caught'
    else
        fail 'self-test: a dashboard page without Cache-Control was NOT caught'
        broken=1
    fi
    cp "$saved" "$NGINX"
    rm -f "$saved"

    # Break 6: a Service other than the dashboard becomes external. No value can do that today, so the
    # forbidden shape is made by editing a render: check 5 must catch it.
    out="$(render values-simple.yaml --set ui.service.type=LoadBalancer)"
    out="$(printf '%s' "$out" | awk 'BEGIN { RS = "\n---\n"; ORS = "\n---\n" }
        /\nkind: Service\n/ && /\n  name: spire-orchestrator\n/ { sub(/\n  type: ClusterIP\n/, "\n  type: NodePort\n") }
        { print }')"
    if external_services "$out" | matches -x 'spire-orchestrator'; then
        FAILED=0; only_ui_external "$out" "self-test" >/dev/null 2>&1
        if [ "$FAILED" -ne 0 ]; then
            pass "self-test: check 5 catches an external Service other than spire-ui"
        else
            fail "self-test: check 5 did NOT catch an external spire-orchestrator Service"
            broken=1
        fi
    else
        fail "self-test: the edited render has no external spire-orchestrator — break 6 tests nothing"
        broken=1
    fi

    # Breaks 7+: the chart's render-time refusals (spec sections 2 and 3). render.sh greps env NAMES,
    # so it cannot see an envFrom or a secretKeyRef by itself; the refusals are the guard, and each one
    # is proven here by rendering its forbidden shape. The render must FAIL, and fail with the refusal's
    # own message: a render that failed for another reason would prove nothing.
    refuses "a repeated chart-owned name on the orchestrator" \
        'orchestrator.extraEnv[0] sets SPIRE_OIDC_CLIENT_ID, which this container already has' \
        --set orchestrator.extraEnv[0].name=SPIRE_OIDC_CLIENT_ID --set orchestrator.extraEnv[0].value=TEST || broken=1
    refuses "a publication permit lifetime that is not a number of seconds" \
        'factory.publicationPermitSeconds is "5m"; give whole seconds from 30 to 3600' \
        --set factory.publicationPermitSeconds=5m || broken=1
    refuses "a publication permit lifetime under 30 seconds" \
        'factory.publicationPermitSeconds is "10"; give whole seconds from 30 to 3600' \
        --set factory.publicationPermitSeconds=10 || broken=1
    refuses "a publication permit lifetime over an hour" \
        'factory.publicationPermitSeconds is "7200"; give whole seconds from 30 to 3600' \
        --set factory.publicationPermitSeconds=7200 || broken=1
    refuses "a slot hold limit with no unit" \
        'factory.slotHoldLimit is "90"; give whole seconds, minutes or hours such as 90m' \
        --set factory.slotHoldLimit=90 || broken=1
    refuses "a slot hold limit of nothing" \
        'factory.slotHoldLimit is "0"; give whole seconds, minutes or hours such as 90m' \
        --set factory.slotHoldLimit=0 || broken=1
    refuses "a host wait with no unit" \
        'factory.hostWait is "60"; give whole seconds, minutes or hours such as 60m' \
        --set factory.hostWait=60 || broken=1
    refuses "a host wait of nothing" \
        'factory.hostWait is "0"; give whole seconds, minutes or hours such as 60m' \
        --set factory.hostWait=0 || broken=1
    refuses "a host wait that is false" \
        'factory.hostWait is "false"; give whole seconds, minutes or hours such as 60m' \
        --set factory.hostWait=false || broken=1
    refuses "a slot hold limit that is false" \
        'factory.slotHoldLimit is "false"; give whole seconds, minutes or hours such as 90m' \
        --set factory.slotHoldLimit=false || broken=1
    refuses "a repeated chart-owned name on the gateway (its database user)" \
        'gateway.extraEnv[0] sets QUARKUS_DATASOURCE_USERNAME, which this container already has' \
        --set gateway.extraEnv[0].name=QUARKUS_DATASOURCE_USERNAME --set gateway.extraEnv[0].value=spire || broken=1
    refuses "a repeated chart-owned name on the worker" \
        'worker.extraEnv[0] sets SPIRE_ENCRYPTION_KEYSET, which this container already has' \
        --set worker.extraEnv[0].name=SPIRE_ENCRYPTION_KEYSET --set worker.extraEnv[0].value=TEST || broken=1
    refuses "a repeated chart-owned name on the dashboard" \
        'ui.extraEnv[0] sets SPIRE_GATEWAY_URL, which this container already has' \
        --set ui.extraEnv[0].name=SPIRE_GATEWAY_URL --set ui.extraEnv[0].value=http://TEST.example.invalid || broken=1
    refuses "the same name twice in one extraEnv" \
        'orchestrator.extraEnv[1] sets TEST_EXTRA_ENV, which this container already has' \
        --set orchestrator.extraEnv[0].name=TEST_EXTRA_ENV --set orchestrator.extraEnv[0].value=TEST \
        --set orchestrator.extraEnv[1].name=TEST_EXTRA_ENV --set orchestrator.extraEnv[1].value=TEST || broken=1
    refuses "SPIRE_ENCRYPTION_KEYSET on the gateway as a plain value" \
        'gateway.extraEnv[0] sets SPIRE_ENCRYPTION_KEYSET' \
        --set gateway.extraEnv[0].name=SPIRE_ENCRYPTION_KEYSET --set gateway.extraEnv[0].value=TEST || broken=1
    refuses "SPIRE_ENCRYPTION_KEYSET on the gateway from another Secret" \
        'gateway.extraEnv[0] sets SPIRE_ENCRYPTION_KEYSET' \
        --set gateway.extraEnv[0].name=SPIRE_ENCRYPTION_KEYSET \
        --set gateway.extraEnv[0].valueFrom.secretKeyRef.name=TEST-other-secret \
        --set gateway.extraEnv[0].valueFrom.secretKeyRef.key=SPIRE_ENCRYPTION_KEYSET || broken=1
    refuses "a gateway extraEnv reading the main Secret" \
        'gateway.extraEnv[0] reads from "TEST-spire-secrets", the main Secret' \
        --set gateway.extraEnv[0].name=TEST_EXTRA_ENV \
        --set gateway.extraEnv[0].valueFrom.secretKeyRef.name=TEST-spire-secrets \
        --set gateway.extraEnv[0].valueFrom.secretKeyRef.key=POSTGRES_PASSWORD || broken=1
    refuses "a gateway extraEnvFrom loading the main Secret" \
        'gateway.extraEnvFrom[0] loads "TEST-spire-secrets", the main Secret' \
        --set gateway.extraEnvFrom[0].secretRef.name=TEST-spire-secrets || broken=1
    refuses "the gateway's database password read from the main Secret" \
        'postgres.gatewayPasswordSecret.name is "TEST-spire-secrets", the main Secret' \
        --set postgres.gatewayPasswordSecret.name=TEST-spire-secrets \
        --set postgres.gatewayPasswordSecret.key=password || broken=1
    refuses "a gateway extraEnv reading the database owner's Secret" \
        'gateway.extraEnv[0] reads from "TEST-db-app", the database owner' \
        --set postgres.passwordSecret.name=TEST-db-app --set postgres.passwordSecret.key=password \
        --set gateway.extraEnv[0].name=TEST_EXTRA_ENV \
        --set gateway.extraEnv[0].valueFrom.secretKeyRef.name=TEST-db-app \
        --set gateway.extraEnv[0].valueFrom.secretKeyRef.key=password || broken=1
    refuses "a gateway extraEnvFrom loading the database owner's Secret" \
        'gateway.extraEnvFrom[0] loads "TEST-db-app", the database owner' \
        --set postgres.passwordSecret.name=TEST-db-app --set postgres.passwordSecret.key=password \
        --set gateway.extraEnvFrom[0].secretRef.name=TEST-db-app || broken=1
    refuses "the gateway's database password read from the owner's Secret" \
        'postgres.gatewayPasswordSecret.name is "TEST-db-app", the database owner' \
        --set postgres.passwordSecret.name=TEST-db-app --set postgres.passwordSecret.key=password \
        --set postgres.gatewayPasswordSecret.name=TEST-db-app \
        --set postgres.gatewayPasswordSecret.key=password || broken=1
    refuses "an empty clusterDomain" \
        'clusterDomain must not be empty' \
        --set clusterDomain= || broken=1
    refuses "a password Secret with a name and no key" \
        'postgres.passwordSecret needs both name and key, or neither' \
        --set postgres.passwordSecret.name=TEST-db-app || broken=1
    refuses "a password Secret with a key and no name" \
        'postgres.gatewayPasswordSecret needs both name and key, or neither' \
        --set postgres.gatewayPasswordSecret.key=password || broken=1
    refuses "a dashboard Service type the chart does not offer" \
        'ui.service.type is "ExternalName"' \
        --set ui.service.type=ExternalName || broken=1

    # The run worker's refusals (M5-AC-34, M5-AC-35) and its extraEnv guard.
    refuses "a run worker with no run namespace" \
        'runWorker.runs.namespace is required' \
        --set runWorker.enabled=true || broken=1
    refuses "the release namespace as the run namespace" \
        'runWorker.runs.namespace is "test-release", the release namespace' \
        --namespace test-release --set runWorker.enabled=true --set runWorker.runs.namespace=test-release || broken=1
    refuses "a latest publisher image" \
        'runWorker.images.publisher resolves to "TEST-registry/spire-publisher:latest"' \
        --set runWorker.enabled=true --set runWorker.runs.namespace="$RUN_NS" \
        --set runWorker.images.publisher=TEST-registry/spire-publisher:latest || broken=1
    refuses "a model proxy image with no tag behind a registry port" \
        'runWorker.images.modelProxy resolves to "TEST-registry:5000/spire-model-proxy"' \
        --set runWorker.enabled=true --set runWorker.runs.namespace="$RUN_NS" \
        --set runWorker.images.modelProxy=TEST-registry:5000/spire-model-proxy || broken=1
    refuses "a chart version of latest for the unit images" \
        'runWorker.images.publisher resolves to "ghcr.io/artyomsv/spire-publisher:latest"' \
        --set runWorker.enabled=true --set runWorker.runs.namespace="$RUN_NS" \
        --set image.tag=latest || broken=1
    refuses "a repeated chart-owned name on the run worker" \
        'runWorker.extraEnv[0] sets SPIRE_RUN_RUNTIME, which this container already has' \
        --set runWorker.enabled=true --set runWorker.runs.namespace="$RUN_NS" \
        --set runWorker.extraEnv[0].name=SPIRE_RUN_RUNTIME --set runWorker.extraEnv[0].value=docker || broken=1
    refuses "an agent image that would have no version" \
        'factory.agentImages.codex resolves to "ghcr.io/artyomsv/spire-agent-codex:latest"' \
        --set runWorker.enabled=true --set runWorker.runs.namespace="$RUN_NS" --set image.tag=latest \
        --set runWorker.images.publisher=TEST-registry/spire-publisher:1 \
        --set runWorker.images.modelProxy=TEST-registry/spire-model-proxy:1 \
        --set runWorker.images.egressProxy=TEST-registry/spire-egress-proxy:1 || broken=1
    refuses "an agent image key that is not a harness name" \
        'factory.agentImages has the key "1bad"' \
        --set factory.agentImages.1bad=TEST-registry/test-agent:1 || broken=1
    refuses "an empty quota key" \
        'runWorker.runs.quota.pods is empty' \
        --set runWorker.enabled=true --set runWorker.runs.namespace="$RUN_NS" \
        --set runWorker.runs.quota.pods= || broken=1
    refuses "a quota raised by an unescaped --set (a nested map)" \
        'runWorker.runs.quota has the key "limits"' \
        --set runWorker.enabled=true --set runWorker.runs.namespace="$RUN_NS" \
        --set runWorker.runs.quota.limits.cpu=24 || broken=1
    refuses "a run disk with no size" \
        'runWorker.runs.disk.size is empty' \
        --set runWorker.enabled=true --set runWorker.runs.namespace="$RUN_NS" \
        --set runWorker.runs.disk.size= || broken=1
    refuses "an unknown seal node canary" \
        'runWorker.sealNodeCanary is "TEST-bad"' \
        --set runWorker.enabled=true --set runWorker.runs.namespace="$RUN_NS" \
        --set runWorker.sealNodeCanary=TEST-bad || broken=1
    refuses "an unknown build lane value" \
        'runWorker.buildLane is "TEST-bad"' \
        --set runWorker.enabled=true --set runWorker.runs.namespace="$RUN_NS" \
        --set runWorker.buildLane=TEST-bad || broken=1
    refuses "an unquoted build lane off, which is YAML's false" \
        'runWorker.buildLane is the YAML bool false; quote it' \
        --set runWorker.enabled=true --set runWorker.runs.namespace="$RUN_NS" \
        --set runWorker.buildLane=false || broken=1
    refuses "a credential proxy mode in the run worker's extraEnv" \
        'runWorker.extraEnv[0] sets SPIRE_RUN_CREDENTIAL_PROXY_MODE, which this container already has' \
        --set runWorker.enabled=true --set runWorker.runs.namespace="$RUN_NS" \
        --set runWorker.extraEnv[0].name=SPIRE_RUN_CREDENTIAL_PROXY_MODE --set runWorker.extraEnv[0].value=REVIEWS || broken=1
    local store=runWorker.runs.egress.store wide
    refuses "a build store with a block and no port" \
        'runWorker.runs.egress.store has the keys cidr; give cidr and port' \
        --set runWorker.enabled=true --set runWorker.runs.namespace="$RUN_NS" \
        --set "$store.cidr=10.20.30.40/32" || broken=1
    refuses "a build store of both shapes" \
        'runWorker.runs.egress.store has the keys cidr,namespace,podLabels,port' \
        --set runWorker.enabled=true --set runWorker.runs.namespace="$RUN_NS" \
        --set "$store.cidr=10.20.30.40/32" --set "$store.namespace=test-store" \
        --set "$store.podLabels.app=test-s3" --set "$store.port=9000" || broken=1
    refuses "a build store in a namespace whose name is empty" \
        'runWorker.runs.egress.store needs a namespace and at least one of its podLabels' \
        --set runWorker.enabled=true --set runWorker.runs.namespace="$RUN_NS" \
        --set "$store.namespace=" --set "$store.podLabels.app=test-s3" --set "$store.port=9000" || broken=1
    refuses "a build store on port 0" \
        'runWorker.runs.egress.store.port is 0' \
        --set runWorker.enabled=true --set runWorker.runs.namespace="$RUN_NS" \
        --set "$store.cidr=10.20.30.40/32" --set "$store.port=0" || broken=1
    refuses "a build store that is a name and no block" \
        'runWorker.runs.egress.store.cidr is "store.example.invalid"' \
        --set runWorker.enabled=true --set runWorker.runs.namespace="$RUN_NS" \
        --set "$store.cidr=store.example.invalid" --set "$store.port=9000" || broken=1
    for wide in 10.0.0.0/8 172.16.0.0/12 192.168.0.0/16 192.0.0.0/8 0.0.0.0/0; do
        refuses "a build store's block of $wide" "store.cidr is $wide, which holds the whole private range" \
            --set runWorker.enabled=true --set runWorker.runs.namespace="$RUN_NS" \
            --set "$store.cidr=$wide" --set "$store.port=9000" || broken=1
    done
    refuses_bad_store_blocks || broken=1
    refuses_bad_store_pods || broken=1
    refuses "a startup time of zero" \
        'runWorker.startupSeconds is 0' \
        --set runWorker.enabled=true --set runWorker.runs.namespace="$RUN_NS" \
        --set runWorker.startupSeconds=0 || broken=1
    refuses "a self-check switch in the run worker's extraEnv" \
        'runWorker.extraEnv[0] sets SPIRE_RUN_K8S_SELF_CHECK. The chart never skips' \
        --set runWorker.enabled=true --set runWorker.runs.namespace="$RUN_NS" \
        --set runWorker.extraEnv[0].name=SPIRE_RUN_K8S_SELF_CHECK --set runWorker.extraEnv[0].value=skip || broken=1

    # The run worker's assertions each catch their own break. A mutated copy of the chart is rendered
    # and the check must fail with ITS message: a render that failed for another reason proves nothing.
    local rbac=templates/run-worker-rbac.yaml ns=templates/run-namespace.yaml
    breaks "pods/exec in the Role" check_run_rbac 'grants pods/exec' "$rbac" \
        's/\["pods\/log"\]/["pods\/log", "pods\/exec"]/' || broken=1
    breaks "get on secrets" check_run_rbac 'may read secrets' "$rbac" \
        '/"secrets"/{n;s/"delete"\]/"delete", "get"]/}' || broken=1
    breaks "patch on networkpolicies" check_run_rbac 'may patch networkpolicies' "$rbac" \
        '/"networkpolicies"/{n;s/"list"\]/"list", "patch"]/}' || broken=1
    breaks "a verb outside the spec's table" check_run_rbac 'differ from the spec' "$rbac" \
        's/"patch"\]/"patch", "watch"]/' || broken=1
    breaks "a Role in another namespace" check_run_rbac 'not in the run namespace' "$rbac" \
        '0,/namespace: {{ include "spire.runNamespace" . }}/s//namespace: default/' || broken=1
    breaks "a ClusterRole" check_run_rbac 'ClusterRole' "$rbac" \
        '$a ---\napiVersion: rbac.authorization.k8s.io/v1\nkind: ClusterRole\nmetadata:\n  name: test-cluster\nrules: []' || broken=1
    breaks "a default-deny that selects only some pods" check_run_namespace 'default-deny does not select every pod' "$ns" \
        's/^  podSelector: {}$/  podSelector: {matchLabels: {role: unit}}/' || broken=1
    breaks "a default-deny that allows egress" check_run_namespace 'default-deny allows something' "$ns" \
        's/^  podSelector: {}$/  podSelector: {}\n  egress:\n    - {}/' || broken=1
    breaks "a run namespace without the restricted label" check_run_namespace 'does not carry pod-security' "$ns" \
        '/pod-security.kubernetes.io\/enforce/d' || broken=1
    breaks "a unit image that ignores the chart's version" check_run_images_edge 'appVersion' templates/_helpers.tpl \
        '/define "spire.runImage"/,/^{{- end -}}/s/(\.root\.Values\.image\.tag | default \.root\.Chart\.AppVersion)/"TEST-wrong"/' || broken=1
    breaks "a harness name in a template" check_no_harness_names 'names a harness' templates/run-worker.yaml \
        '1i # test codex' || broken=1
    breaks "a hyphenated harness name in a template" check_no_harness_names 'names a harness' templates/run-worker.yaml \
        '1i # test claude-code' || broken=1
    breaks "a run worker that ignores its switch" check_run_off 'with runWorker.enabled false' templates/run-worker.yaml \
        's/{{- if \.Values\.runWorker\.enabled }}/{{- if true }}/' || broken=1
    breaks "a quota that ignores the switch" check_run_off 'ResourceQuota is rendered' "$ns" \
        's/{{- if \.Values\.runWorker\.enabled }}/{{- if true }}/' || broken=1
    breaks "a quota without limits.memory" check_run_namespace 'quota lacks limits\.memory' "$ns" \
        's/ "limits\.memory"//' || broken=1
    breaks "a quota in another namespace" check_run_namespace 'no ResourceQuota spire-run-units' "$ns" \
        '/name: spire-run-units/{n;s/namespace: .*/namespace: default/}' || broken=1
    local rw=templates/run-worker.yaml
    breaks "a node canary that ignores its value" check_run_worker_pod 'SEAL_NODE_CANARY is' "$rw" \
        's/value: {{ \.Values\.runWorker\.sealNodeCanary | quote }}/value: "none"/' || broken=1
    breaks "a credential proxy mode that leaves drafts unproxied" check_run_worker_pod 'CREDENTIAL_PROXY_MODE is' "$rw" \
        's/^  value: ALL$/  value: REVIEWS/' || broken=1
    breaks "a build lane that ignores its value" check_run_worker_pod 'SPIRE_RUN_BUILD_LANE is' "$rw" \
        's/value: {{ \.Values\.runWorker\.buildLane | quote }}/value: "off"/' || broken=1
    breaks "a host name that is not passed on" check_run_worker_pod 'SPIRE_RUN_HOST_ID is' "$rw" \
        's/value: {{ \.Values\.runWorker\.hostId | default "" | quote }}/value: ""/' || broken=1
    breaks "a chart that skips the self-check" check_run_worker_pod 'sets SPIRE_RUN_K8S_SELF_CHECK' "$rw" \
        's/^- name: SPIRE_RUN_K8S_SEAL_NODE_CANARY$/- name: SPIRE_RUN_K8S_SELF_CHECK\n  value: skip\n&/' || broken=1
    breaks "worker labels that differ from the pod's" check_run_worker_pod 'differs from the run worker pod' "$rw" \
        's/value: {{ include "spire\.runWorker\.podLabelList" \. | quote }}/value: "app.kubernetes.io\/name=spire"/' || broken=1
    breaks "pod labels that differ from the worker labels" check_run_worker_pod 'differs from the run worker pod' "$rw" \
        's/{{- include "spire\.runWorker\.podLabels" \. | nindent 8 }}/app.kubernetes.io\/name: spire/' || broken=1
    breaks "a liveness probe with the default timeout" check_run_worker_pod "timeoutSeconds is ''" "$rw" \
        '/timeoutSeconds: 5/d' || broken=1
    # The drain: each part taken away once.
    breaks "a drain with no time for it" check_run_drain 'the pod has the drain and 90 s' "$rw" \
        's/{{- \$grace := add \$drain 90 }}/{{- $grace := 90 }}/' || broken=1
    breaks "a drain with no time for the stop" check_run_drain 'the pod has the drain and 90 s' "$rw" \
        's/{{- \$grace := add \$drain 90 }}/{{- $grace := $drain }}/' || broken=1
    breaks "a pod that does not ask its worker to drain" check_run_drain 'the pod drains before it is stopped' "$rw" \
        's/^            preStop:$/            postStart:/' || broken=1
    breaks "a hook with a time of its own" check_run_drain 'the hook drains for as long' "$rw" \
        's/spire-drain", {{ \$drain | quote }}/spire-drain", "60"/' || broken=1
    breaks "an old worker that stops first" check_run_drain 'stops only when the new one is ready' "$rw" \
        's/maxSurge: 1, maxUnavailable: 0/maxSurge: 0, maxUnavailable: 1/' || broken=1
    breaks "a liveness restart that may last a whole drain" check_run_drain 'the livenessProbe has not 90 s' "$rw" \
        '/timeoutSeconds: 5/,/startupProbe:/{/terminationGracePeriodSeconds: 90/d}' || broken=1
    breaks "a startup restart that may last a whole drain" check_run_drain 'the startupProbe has not 90 s' "$rw" \
        '/startupProbe:/,/securityContext/{/terminationGracePeriodSeconds: 90/d}' || broken=1
    breaks "the cluster's default token beside a drain" check_run_drain 'default token of the cluster is not mounted' "$rw" \
        's/automountServiceAccountToken: {{ eq \$drain 0 }}/automountServiceAccountToken: true/' || broken=1
    breaks "a token that ends in a drain" check_run_drain 'less than five times' "$rw" \
        's/{{ max 600 (mul 6 \$grace) }}/3607/' || broken=1
    breaks "a token that Kubernetes refuses" check_run_short_drain 'drain of 1 s the token lives .546. s' "$rw" \
        's/{{ max 600 (mul 6 \$grace) }}/{{ mul 6 $grace }}/' || broken=1
    breaks "a token where no client looks" check_run_drain 'where the Kubernetes client looks' "$rw" \
        's/mountPath: \/var\/run\/secrets\/kubernetes\.io\/serviceaccount/mountPath: \/TEST/' || broken=1
    breaks "a token with no certificate beside it" check_run_drain "server's certificate is beside" "$rw" \
        's/name: kube-root-ca\.crt/name: test-other/' || broken=1
    breaks "a token with no namespace beside it" check_run_drain "pod's namespace is beside" "$rw" \
        's/- path: namespace/- path: test-other/' || broken=1
    catches "a drain switched off" check_run_drain "SPIRE_RUN_DRAIN_SECONDS is '0'" \
        --set runWorker.drainSeconds=0 || broken=1
    breaks "a missing drain time that is refused" check_run_no_drain 'drainSeconds null with the smallest quota .* was refused' "$rw" \
        '/\$value := \.Values\.runWorker\.drainSeconds/{n;s/{{- if kindIs "invalid" \$value -}}/{{- if false -}}/}' || broken=1
    breaks "a negative drain" check_run_no_drain 'a drain of -1 is not refused' "$rw" \
        's/\^(0|\[1-9\]\[0-9\]{0,4})\$/^-?(0|[1-9][0-9]{0,4})$/' || broken=1
    breaks "a drain in words" check_run_no_drain 'a drain of abc is not refused' "$rw" \
        's/\^(0|\[1-9\]\[0-9\]{0,4})\$/^(0|[1-9][0-9]{0,4}|abc)$/' || broken=1
    breaks "a drain longer than the script takes" check_run_no_drain 'a drain of 100000 is not refused' "$rw" \
        's/\^(0|\[1-9\]\[0-9\]{0,4})\$/^(0|[1-9][0-9]{0,5})$/' || broken=1
    breaks "a refused drain time in the log" check_run_no_drain 'a refused drain time is printed' "$rw" \
        's/{{- fail "\(runWorker\.drainSeconds must be [^"]*\)" -}}/{{- fail (printf "\1 %s" $seconds) -}}/' || broken=1
    breaks "the longest drain refused" check_run_no_drain 'not true: the longest drain reaches the pod' "$rw" \
        's/\^(0|\[1-9\]\[0-9\]{0,4})\$/^(0|[1-9][0-9]{0,3})$/' || broken=1
    breaks "a hook without a drain" check_run_no_drain 'the pod has no hook' "$rw" \
        '/volumeMounts:/,/lifecycle:/s/^          lifecycle:$/          {{- end }}\n          {{- if true }}\n          lifecycle:/' || broken=1
    breaks "a token of its own without a drain" check_run_no_drain 'the pod has no token of its own' "$rw" \
        '/terminationGracePeriodSeconds: {{ \$grace }}/{n;s/{{- if \$drain }}/{{- if true }}/}' || broken=1
    breaks "a probe with a time of its own without a drain" check_run_no_drain 'no probe has a time of its own' "$rw" \
        '/timeoutSeconds: 5/{n;s/{{- if \$drain }}/{{- if true }}/}' || broken=1
    breaks "a startup probe shorter than startupSeconds" check_run_worker_pod 'less than the self-check needs' "$rw" \
        's/failureThreshold: {{ div .*/failureThreshold: 5/' || broken=1
    breaks "a startupSeconds below what the self-check needs" check_run_worker_pod 'less than the self-check needs' values.yaml \
        's/^  startupSeconds: 480$/  startupSeconds: 300/' || broken=1
    # The slots and the quota's room for them. Each rule is broken once, and its own assertion must say so.
    local rq=templates/_run-quota.tpl sizes=files/unit-sizes.yaml
    breaks "a build slot number that ignores its value" check_run_slots "are '1/4'" "$rw" \
        's/"worker" \.Values\.runWorker "key" "buildConcurrency") | quote/"worker" (dict "buildConcurrency" 1) "key" "buildConcurrency") | quote/' || broken=1
    breaks "a review slot number that ignores its value" check_run_slots "are '3/2'" "$rw" \
        's/"worker" \.Values\.runWorker "key" "reviewConcurrency") | quote/"worker" (dict "reviewConcurrency" 2) "key" "reviewConcurrency") | quote/' || broken=1
    breaks "a default of two build slots" check_run_slots "is '2' by default" values.yaml \
        's/^  buildConcurrency: 1$/  buildConcurrency: 2/; s/pods: "27"/pods: "29"/; s/requests\.cpu: "4"/requests.cpu: "5"/; s/requests\.memory: 10Gi/requests.memory: 12Gi/; s/limits\.cpu: "32"/limits.cpu: "40"/; s/limits\.memory: 35Gi/limits.memory: 43Gi/' || broken=1
    breaks "topics with one partition" check_run_slots "SPIRE_RUN_TOPIC_PARTITIONS is '1'" "$rw" \
        '/SPIRE_RUN_TOPIC_PARTITIONS/{n;s/{{ include "spire\.runWorker\.partitions" \. | quote }}/"1"/;}' || broken=1
    breaks "a missing slot number that is refused" check_run_slots "no number set are 'refused" "$rq" \
        's/{{- if kindIs "invalid" \$value -}}/{{- if false -}}/' || broken=1
    breaks "a slot number of 0" check_run_slots 'build slot number of 0 is not refused' "$rq" \
        's/0\*\[1-9\]\[0-9\]{0,9}/[0-9]{1,10}/' || broken=1
    breaks "a negative slot number" check_run_slots 'build slot number of -1 is not refused' "$rq" \
        's/\[+\]?0/[+-]?0/' || broken=1
    breaks "a slot number that starts as a number" check_run_slots 'build slot number of 1\.5 is not refused' "$rq" \
        's/\[0-9\]{0,9}\$/[0-9]{0,9}/' || broken=1
    breaks "a slot number in words" check_run_slots 'build slot number of two is not refused' "$rq" \
        's/\^\[+\]?0\*\[1-9\]\[0-9\]{0,9}\$/^([+]?0*[1-9][0-9]{0,9}|two)$/' || broken=1
    breaks "a slot number above what the worker can read" check_run_slots 'number of 2147483648 is not refused' "$rq" \
        's/(atoi \$slots) 2147483647/(atoi $slots) 9999999999/' || broken=1
    breaks "a slot number rendered as it was typed" check_run_slots "are rendered as '03/" "$rq" \
        's/{{- atoi \$slots -}}/{{- $slots -}}/' || broken=1
    breaks "a large slot number in a values file" check_run_slots 'a million build slots is not refused with' "$rq" \
        's/{{- if kindIs "float64" \$value -}}/{{- if false -}}/' || broken=1
    breaks "a fraction that is rounded" check_run_slots 'number of 1\.5 in a values file is not refused' "$rq" \
        's/{{- if eq (floor \$value) \$value -}}/{{- if true -}}/' || broken=1
    breaks "a build pool set in extraEnv" check_run_slots 'BUILD_RUNS_MAX_CONCURRENCY in extraEnv is not refused' "$rq" \
        's/"SMALLRYE_MESSAGING_WORKER_BUILD_RUNS_MAX_CONCURRENCY"/"TEST_OTHER"/' || broken=1
    breaks "a review pool set in extraEnv" check_run_slots 'REVIEW_RUNS_MAX_CONCURRENCY in extraEnv is not refused' "$rq" \
        's/"SMALLRYE_MESSAGING_WORKER_REVIEW_RUNS_MAX_CONCURRENCY"/"TEST_OTHER"/' || broken=1
    breaks "a build pool set in extraEnv for a profile" check_run_slots \
        '_PROD_SMALLRYE_MESSAGING_WORKER_BUILD_RUNS_MAX_CONCURRENCY in extraEnv is not refused' "$rq" \
        's/^{{- \$name = regexReplaceAll .*$//' || broken=1
    breaks "a review pool set in extraEnv for a profile" check_run_slots \
        '_PROD_SMALLRYE_MESSAGING_WORKER_REVIEW_RUNS_MAX_CONCURRENCY in extraEnv is not refused' "$rq" \
        's/^{{- \$name = regexReplaceAll .*$//' || broken=1
    breaks "an agent limit that ignores its value" check_agent_limits "set limits of an agent are '2000/8192'" "$rw" \
        's/value: {{ include "spire\.runWorker\.agentLimit" (dict "root" \. "name" "cpu") | quote }}/value: "2000"/' || broken=1
    breaks "a quota that counts the default agent" check_agent_limits 'memory of larger agents is not refused' "$rq" \
        's/(max 0 (sub \$limit (index \$sizes\.unitPod\.agentLimits \$resource)))/0/' || broken=1
    breaks "an agent limit set in extraEnv" check_agent_limits 'limit in extraEnv is not refused' "$rq" \
        's/"SPIRE_RUN_AGENT_MEMORY_MIB"/"TEST_OTHER"/' || broken=1
    breaks "a toolchain image that ignores the chart's version" check_toolchain_images 'expected the registry' templates/_helpers.tpl \
        '/define "spire.toolchainImages"/,$s/= include "spire\.runImage" .* -}}/= "TEST-wrong" -}}/' || broken=1
    breaks "a toolchain image that needs the same spelling of its harness" check_toolchain_images 'with the two spellings' templates/_helpers.tpl \
        's/(has (\$harness | lower | replace "-" "_") \$agents)/(has $harness $agents)/' || broken=1
    breaks "a toolchain image the orchestrator is not told" check_toolchain_images 'on the orchestrator' templates/orchestrator.yaml \
        's/^- name: SPIRE_FACTORY_TOOLCHAIN_IMAGES$/- name: TEST_OTHER/' || broken=1
    breaks "a toolchain list that restarts no pod" check_toolchain_images 'on the orchestrator' templates/orchestrator.yaml \
        's/^  value: {{ \. | quote }}$/  valueFrom: {configMapKeyRef: {name: spire-config, key: TEST_OTHER}}/' || broken=1
    breaks "one toolchain image listed twice" check_toolchain_images 'two spellings of its harness is not refused' templates/_helpers.tpl \
        's/{{- if hasKey \$seen \$entry -}}/{{- if false -}}/' || broken=1
    breaks "a toolchain image at the tag latest" check_toolchain_images 'stopped by a toolchain image nobody asked for' templates/_helpers.tpl \
        's/\$\.Values\.runWorker\.enabled \$versioned (has/$.Values.runWorker.enabled (has/' || broken=1
    breaks "a null toolchain image that stays listed" check_toolchain_images 'with every name null' templates/_helpers.tpl \
        's/ \$agents) (not (kindIs "invalid" \$image)) -}}/ $agents) -}}/' || broken=1
    breaks "a toolchain image of a null harness" check_toolchain_images 'for an added harness that is null' templates/_helpers.tpl \
        's/^{{- if not (kindIs "invalid" \$image) -}}$/{{- if true -}}/' || broken=1
    breaks "a null agent image that is rendered" check_toolchain_images "operator's own is rendered although" templates/_helpers.tpl \
        's/enabled (not (kindIs "invalid" \$image)) -}}/enabled -}}/' || broken=1
    breaks "a refusal that prints the toolchain image" check_toolchain_images 'printed with what it holds' templates/_helpers.tpl \
        's/(printf "%s is not one image reference: it holds a comma, an equals sign or a space\." \$path)/(printf "%s is not one image reference: %s" $path $value)/' || broken=1
    # The guide against the chart: a size that the chart changes and the guide does not, and each number column of the guide.
    breaks "a unit that grew and a guide that did not" check_run_quota_guide "one more build slot was refused" "$sizes" \
        's/limits: {cpuMillis: 2500, memoryMi: 4608}/limits: {cpuMillis: 2500, memoryMi: 4609}/' || broken=1
    breaks "a unit that shrank and a guide that did not" check_run_quota_guide 'less one step of limits\.memory is not refused' "$sizes" \
        's/limits: {cpuMillis: 2500, memoryMi: 4608}/limits: {cpuMillis: 2500, memoryMi: 4607}/' || broken=1
    breaks "a default quota that the guide does not know" check_run_quota_guide "guide's pods \(6 more, 27 by default" values.yaml \
        's/pods: "27"/pods: "28"/' || broken=1
    misguides "a wrong room for one more slot" "guide's pods \(7 more" 's/^| `pods` | 6 |/| `pods` | 7 |/' || broken=1
    misguides "a room with no unit" 'requests\.memory has a cell that is not a quantity of it: 2752$' \
        's/^| `requests\.memory` | 2752Mi |/| `requests.memory` | 2752 |/' || broken=1
    misguides "a count with a unit" 'pods has a cell that is not a quantity of it: 27m$' \
        's/^| `pods` | 6 | 27 |/| `pods` | 6 | 27m |/' || broken=1
    misguides "an example with another number of builds" 'slot numbers .* For 2 reviews, 1 builds' \
        's/^  buildConcurrency: 2$/  buildConcurrency: 1/' || broken=1
    misguides "a wrong default slot number" 'slot numbers .*buildConcurrency. \(1\)' \
        's/`runWorker\.buildConcurrency` (1)/`runWorker.buildConcurrency` (2)/' || broken=1
    # A cell is text and never a command. The array must be one that this script has: with set -u an unknown name stops the
    # script before the command runs. The first cell is what one more slot needs, the second the default.
    local ran column
    ran="$(mktemp -u)"
    for column in 's/^\(| `pods` | \)6 |' 's/^\(| `pods` | 6 | \)27 |'; do
        misguides "a command in a cell" 'pods has a cell that is not a quantity of it: SMALLEST_QUOTA\[' \
            "$column/\\1SMALLEST_QUOTA[\$(touch\${IFS}${ran//\//\\\/})] |/" || broken=1
    done
    if [ -e "$ran" ]; then
        fail "self-test: check_run_quota_guide ran a command that a cell of the guide held"
        rm -f "$ran"
        broken=1
    else
        pass "self-test: check_run_quota_guide runs no command that a cell of the guide holds"
    fi
    misguides "an example that is not the table's" "guide's limits\.cpu \(9000m more" 's/limits\.cpu: "41"/limits.cpu: "42"/' || broken=1
    misguides "an example for Java builds that is too small" "example for Java builds was refused.*limits\.memory is 56Gi" \
        's/limits\.memory: 59Gi/limits.memory: 56Gi/' check_run_quota_examples || broken=1
    misguides "an example for Java builds with no quota" "example for Java builds has no limits or no quota" \
        '/limits\.cpu: "44"/d' check_run_quota_examples || broken=1
    misguides "a --set example that lowers the quota" "limits\.cpu in .* was refused.*limits\.cpu is 24" \
        's/cpu=41/cpu=24/' check_run_quota_examples || broken=1
    breaks "a refusal that names a quota too small" check_run_quota_examples 'limits\.cpu in run-namespace\.yaml was refused' templates/run-namespace.yaml \
        's/cpu=41/cpu=24/' || broken=1
    breaks "a values comment that names a quota too small" check_run_quota_examples 'limits\.cpu in values\.yaml was refused' values.yaml \
        's/cpu=41/cpu=24/' || broken=1
    misguides "a table with a row missing" "no row for requests\.storage" '/^| `requests\.storage`/d' || broken=1
    breaks "a drain set in extraEnv for a profile" check_run_slots '_PROD_SPIRE_RUN_DRAIN_SECONDS in extraEnv is not refused' "$rq" \
        's/"SPIRE_RUN_DRAIN_SECONDS"/"TEST_OTHER"/' || broken=1
    breaks "a run disk set in extraEnv for a profile" check_run_slots '_PROD_SPIRE_RUN_K8S_DISK_SIZE in extraEnv is not refused' "$rq" \
        's/"SPIRE_RUN_K8S_DISK_SIZE"/"TEST_OTHER"/' || broken=1
    breaks "a startup probe number that is not a number" check_run_worker_pod 'numbers are not whole numbers' "$rw" \
        's/failureThreshold: {{ div .*/failureThreshold: a[0]/' || broken=1
    breaks "a pool set in extraEnv with dots" check_run_slots 'build-runs\.max-concurrency in extraEnv is not refused' "$rq" \
        's/regexReplaceAll "\[^A-Za-z0-9\]" (toString \$e\.name) "_" | upper/toString $e.name/' || broken=1
    breaks "build slots counted with the build lane off" check_run_quota_fits 'with the build lane off was refused' "$rq" \
        's/{{- \$builds = 0 -}}//' || broken=1
    breaks "no slots counted with the build lane off" check_run_quota_refuses 'with the build lane off is not refused' "$rq" \
        's/{{- \$builds = 0 -}}/{{- $builds = 0 -}}{{- $reviews = 0 -}}/' || broken=1
    breaks "a quota check that asks for more than the smallest quota" check_run_quota_fits 'default slots was refused' "$sizes" \
        's/limits: {cpuMillis: 2500, memoryMi: 4608}/limits: {cpuMillis: 2501, memoryMi: 4608}/' || broken=1
    breaks "a quota check with no least request" check_run_quota_refuses "under the clone's requests is not refused" "$sizes" \
        's/leastRequests: {cpuMillis: 250, memoryMi: 256}/leastRequests: {cpuMillis: 0, memoryMi: 0}/' || broken=1
    breaks "a quota check that ignores the agent's limits" check_run_quota_fits 'more than its limits was refused' "$rq" \
        's/min (atoi \.agent) \.limit/atoi .agent/' || broken=1
    breaks "a quota check with no pod for a sign-in" check_run_quota_refuses 'with pods 22 is not refused' "$rq" \
        's/(add (mul 3 \$units) 1 \$selfCheck\.pods)/(add (mul 3 $units) $selfCheck.pods)/' || broken=1
    breaks "a quota check with no pods for a self-check" check_run_quota_refuses 'with pods 22 is not refused' "$rq" \
        's/(add (mul 3 \$units) 1 \$selfCheck\.pods)/(add (mul 3 $units) 1)/' || broken=1
    breaks "a quota check that forgets what a self-check requests" check_run_quota_refuses 'requests\.memory 9151Mi is not refused' "$rq" \
        's/ (index \$selfCheck\.requests \$resource)//' || broken=1
    breaks "a quota check that forgets the limits of a self-check" check_run_quota_refuses 'limits\.memory 33151Mi is not refused' "$rq" \
        's/ (index \$selfCheck\.limits \$resource)//' || broken=1
    breaks "a quota check that counts the reviews of one run worker" check_run_quota_refuses 'with pods 22 is not refused' "$rq" \
        's/mul \$workers (add \$reviews \$builds)/add $reviews (mul $workers $builds)/' || broken=1
    breaks "a quota check that counts the builds of one run worker" check_run_quota_refuses 'with pods 22 is not refused' "$rq" \
        's/mul \$workers (add \$reviews \$builds)/add (mul $workers $reviews) $builds/' || broken=1
    breaks "a quota check that counts the disks of one run worker" check_run_quota_refuses 'persistentvolumeclaims 3 is not refused' "$rq" \
        's/\$buildUnits := mul \$workers \$builds/$buildUnits := $builds/' || broken=1
    breaks "a quota check that counts two run workers without a drain" check_run_no_drain 'for each slot once was refused' "$rq" \
        's/\$workers := \$replicas/$workers := mul 2 $replicas/' || broken=1
    breaks "a quota check that counts the only run worker twice without a drain" check_run_no_drain 'for each slot once was refused' "$rq" \
        's/{{- if \$isTwice -}}/{{- if true -}}/' || broken=1
    breaks "a quota check that counts a self-check without a drain" check_run_no_drain 'for each slot once was refused' "$rq" \
        's/ternary \$sizes\.selfCheck \$none \$isTwice/$sizes.selfCheck/' || broken=1
    breaks "a quota check that counts one claim for a build" check_run_quota_refuses 'persistentvolumeclaims 3 is not refused' "$rq" \
        's/"need" (mul 2 \$buildUnits))/"need" $buildUnits)/' || broken=1
    breaks "a quota check that counts one disk for a build" check_run_quota_refuses 'requests\.storage 8191Mi is not refused' "$rq" \
        's/(add (atoi \$disk) (max (atoi \$disk) \$sizes\.checkDiskMi))/(atoi $disk)/' || broken=1
    breaks "a quota check that forgets a check's own disk" check_run_quota_refuses 'storage for a 1Gi run disk is not refused' "$rq" \
        's/(max (atoi \$disk) \$sizes\.checkDiskMi)/(atoi $disk)/' || broken=1
    breaks "a quota check that forgets the disk of the build before" check_run_quota_refuses \
        'storage for a 5Gi run disk is not refused' "$rq" \
        's/(max (atoi \$disk) \$sizes\.checkDiskMi)/$sizes.checkDiskMi/' || broken=1
    breaks "an agent request that cannot be read counted as 0" check_run_quota_fits \
        'beside an agent request the template does not read was refused' "$rq" \
        's/^{{- if \$agent -}}$/{{- $agent = $agent | default "0" -}}{{- if $agent -}}/' || broken=1
    breaks "a run disk that cannot be read counted as 0" check_run_quota_fits \
        'beside a run disk the template does not read was refused' "$rq" \
        's/^{{- if \$disk -}}$/{{- $disk = $disk | default "0" -}}{{- if $disk -}}/' || broken=1
    breaks "a web pod that requests less CPU" check_run_quota_refuses 'requests\.cpu 3199m is not refused' "$sizes" \
        's/requests: {cpuMillis: 50, memoryMi: 64}/requests: {cpuMillis: 49, memoryMi: 64}/' || broken=1
    breaks "a web pod that requests less memory" check_run_quota_refuses 'requests\.memory 9151Mi is not refused' "$sizes" \
        's/requests: {cpuMillis: 50, memoryMi: 64}/requests: {cpuMillis: 50, memoryMi: 63}/' || broken=1
    breaks "a web pod with a lower CPU limit" check_run_quota_refuses 'limits\.cpu 30499m is not refused' "$sizes" \
        's/limits: {cpuMillis: 500, memoryMi: 256}/limits: {cpuMillis: 499, memoryMi: 256}/' || broken=1
    breaks "a web pod with a lower memory limit" check_run_quota_refuses 'limits\.memory 33151Mi is not refused' "$sizes" \
        's/limits: {cpuMillis: 500, memoryMi: 256}/limits: {cpuMillis: 500, memoryMi: 255}/' || broken=1
    # The number of run workers.
    breaks "a number of run workers that ignores its value" check_run_replicas "a value of 2: replicas is '1'" "$rw" \
        's/^  replicas: {{ .* }}$/  replicas: 1/' || broken=1
    breaks "a default of two run workers" check_run_replicas "the default: replicas is '2'" values.yaml \
        's/^  replicas: 1$/  replicas: 2/' || broken=1
    breaks "two run workers where none are named" check_run_replicas "a missing value: replicas is '2'" "$rq" \
        's/{{- \$asked = 1 -}}/{{- $asked = 2 -}}/' || broken=1
    breaks "no run worker" check_run_replicas 'replica number of 0 is not refused' "$rq" \
        's/"^\[1-9\]\[0-9\]?\$" \$replicas/"^[0-9][0-9]?$" $replicas/' || broken=1
    breaks "a negative number of run workers" check_run_replicas 'replica number of -1 is not refused' "$rq" \
        's/"^\[1-9\]\[0-9\]?\$" \$replicas/"^-?[1-9][0-9]?$" $replicas/' || broken=1
    breaks "a run worker and a half" check_run_replicas 'replica number of 1\.5 is not refused' "$rq" \
        's/"^\[1-9\]\[0-9\]?\$" \$replicas/"^[1-9][0-9]?" $replicas/' || broken=1
    breaks "a number of run workers in words" check_run_replicas 'replica number of two is not refused' "$rq" \
        's/"^\[1-9\]\[0-9\]?\$" \$replicas/"^([1-9][0-9]?|two)$" $replicas/' || broken=1
    breaks "a run worker with no partition" check_run_replicas 'one replica more than the partitions is not refused' "$rq" \
        's/(gt (atoi \$replicas) \$most)/false/' || broken=1
    breaks "partitions that the limit does not know" check_run_replicas "one for each partition: replicas is 'refused" "$rw" \
        '/SPIRE_RUN_TOPIC_PARTITIONS/{n;s/{{ include "spire\.runWorker\.partitions" \. | quote }}/"20"/;}' || broken=1
    breaks "partitions set in extraEnv for a profile" check_run_replicas 'extraEnv for a profile is not refused' "$rq" \
        's/eq \$name "SPIRE_RUN_TOPIC_PARTITIONS"/eq $name "TEST_OTHER"/' || broken=1
    breaks "run workers on any node" check_run_replicas 'run workers are spread over the nodes' "$rw" \
        's/^          topologyKey: kubernetes\.io\/hostname$/          topologyKey: test.example\/other/' || broken=1
    breaks "a spread that must be kept" check_run_replicas 'starts although it cannot be spread' "$rw" \
        's/whenUnsatisfiable: ScheduleAnyway/whenUnsatisfiable: DoNotSchedule/' || broken=1
    breaks "a spread that counts the old pods" check_run_replicas 'older version do not count' "$rw" \
        '/matchLabelKeys: \[pod-template-hash\]/d' || broken=1
    breaks "a spread that counts nothing" check_run_replicas 'the spread counts the run workers' "$rw" \
        '/include "spire\.runWorker\.podLabels" \. | nindent 14/d' || broken=1
    breaks "a budget that blocks every node drain" check_run_replicas 'lets one run worker be missing' "$rw" \
        's/^  maxUnavailable: 1$/  minAvailable: 1/' || broken=1
    breaks "a budget that a run worker that never starts blocks" check_run_replicas 'not ready blocks no node drain' "$rw" \
        '/^  unhealthyPodEvictionPolicy: AlwaysAllow$/d' || broken=1
    breaks "a budget that counts nothing" check_run_replicas 'disruption budget counts the run workers' "$rw" \
        '/include "spire\.runWorker\.podLabels" \. | nindent 6/d' || broken=1
    breaks "a quota for one of the run workers" check_run_replicas_quota 'two run workers with pods 40 is not refused' "$rq" \
        's/mul 2 \$replicas/mul 2 1/' || broken=1
    breaks "a quota without a drain that forgets the pods of the stopped run workers" check_run_replicas_quota \
        'without a drain for two run workers with pods 40 is not refused' "$rq" 's/{{- if \$isTwice -}}/{{- if $drains -}}/' || broken=1
    breaks "a refusal that does not name the pods of the stopped run workers" check_run_replicas_quota \
        'drain that is too small is not refused with' "$rq" 's/, with every slot counted twice, because a run worker that a deploy stops[^"]*//' || broken=1
    breaks "a refusal that promises several run workers a smaller quota" check_run_replicas_quota \
        'a drain for two run workers is not refused with' "$rq" 's/ternary "" "; 0 switches that off"/ternary "; 0 switches that off" "; 0 switches that off"/' || broken=1
    breaks "a refusal that does not name the run workers" check_run_replicas_quota 'too small for two run workers is not refused with' "$rq" \
        's/\$reviews \$builds \$each \$twice/$reviews $builds "" $twice/' || broken=1
    breaks "a self-check beside a sibling that is not counted" check_run_replicas_quota 'without a drain for two run workers with pods 40 is not refused' "$rq" \
        's/ternary \$sizes\.selfCheck \$none \$isTwice/ternary $sizes.selfCheck $none $drains/' || broken=1
    misguides "a quota without a drain that is too small under load" 'without a drain while work runs: 23 pods' \
        's/^  23 pods, 3200m/  20 pods, 3200m/' check_run_no_drain_guide || broken=1
    misguides "a wrong room for one more run worker" "guide's pods for one more run worker \(17 more" \
        's/^| `pods` | 18 | 45 |/| `pods` | 17 | 45 |/' check_run_replicas_guide || broken=1
    misguides "a wrong quota for two run workers" "guide's pods for one more run worker \(18 more, 46" \
        's/^| `pods` | 18 | 45 |/| `pods` | 18 | 46 |/' check_run_replicas_guide || broken=1
    misguides "an example for two run workers that is too small" 'example for two run workers was refused' \
        's/^      pods: "45"$/      pods: "40"/' check_run_replicas_guide || broken=1
    catches "a build lane switched off" check_run_worker_pod "SPIRE_RUN_BUILD_LANE is 'off'" \
        --set-string runWorker.buildLane=off || broken=1
    # The budget and the timeouts come from the render: inputs the old values.yaml read could not see.
    catches "a startupSeconds lowered by --set" check_run_worker_pod 'less than the self-check needs' \
        --set runWorker.startupSeconds=300 || broken=1
    catches "a unit start timeout raised through extraEnv" check_run_worker_pod 'less than the self-check needs' \
        --set runWorker.extraEnv[0].name=SPIRE_RUN_K8S_UNIT_START_TIMEOUT --set-string runWorker.extraEnv[0].value=600s || broken=1
    catches "a seal deadline raised through extraEnv" check_run_worker_pod 'less than the self-check needs' \
        --set runWorker.extraEnv[0].name=SPIRE_RUN_K8S_SEAL_DEADLINE --set-string runWorker.extraEnv[0].value=PT10M || broken=1
    catches "a timeout set from a reference" check_run_worker_pod 'budget could not be read' \
        --set runWorker.extraEnv[0].name=SPIRE_RUN_K8S_SEAL_DEADLINE \
        --set runWorker.extraEnv[0].valueFrom.configMapKeyRef.name=test-config \
        --set runWorker.extraEnv[0].valueFrom.configMapKeyRef.key=TEST || broken=1

    FAILED=0
    return "$broken"
}

# What the run worker refuses at its start as a build store, the chart refuses before it installs anything.
# KubernetesStoreSettingsTest holds the same input for the run worker.
refuses_bad_store_blocks() {
    local store=runWorker.runs.egress.store bad broken=0
    local on=(--set runWorker.enabled=true --set runWorker.runs.namespace="$RUN_NS")
    # int reads true as 1, so a port is checked as text first.
    for bad in true 9000.5 09000 65536; do
        refuses "a build store on port $bad" "store.port is $bad; give a whole number" \
            "${on[@]}" --set "$store.cidr=10.20.30.40/32" --set "$store.port=$bad" || broken=1
    done
    for bad in 10.20.30.400/32 10.20.30.256/32 010.20.30.40/32 10.20.30.40/33; do
        refuses "a build store's malformed block $bad" "store.cidr is \"$bad\"; give one IPv4 block" \
            "${on[@]}" --set "$store.cidr=$bad" --set "$store.port=9000" || broken=1
    done
    for bad in 169.254.169.254/32 127.0.0.1/32 127.20.0.0/16; do
        refuses "a build store's block $bad" "store.cidr is $bad, which is inside loopback or link-local" \
            "${on[@]}" --set "$store.cidr=$bad" --set "$store.port=9000" || broken=1
    done
    return "$broken"
}

refuses_bad_store_pods() {
    local store=runWorker.runs.egress.store bad broken=0 a63 a253
    local on=(--set runWorker.enabled=true --set runWorker.runs.namespace="$RUN_NS" --set "$store.port=9000")
    a63="$(printf '%063d' 0 | tr 0 a)"
    a253="$(printf '%0253d' 0 | tr 0 a)"
    refuses "a build store whose podLabels are a list" "store needs a namespace and at least one of its podLabels" \
        "${on[@]}" --set "$store.namespace=test-store" --set "$store.podLabels={app}" || broken=1
    for bad in Test-store test.store test-store- "a$a63"; do
        refuses "a build store in the namespace $bad" "store.namespace is \"$bad\"" \
            "${on[@]}" --set "$store.namespace=$bad" --set "$store.podLabels.app=test-s3" || broken=1
    done
    for bad in "" store/main -store "a$a63"; do
        refuses "a build store's label value '$bad'" "store.podLabels has the value \"$bad\" for the key \"app\"" \
            "${on[@]}" --set "$store.namespace=test-store" --set "$store.podLabels.app=$bad" || broken=1
    done
    for bad in -app app/ TEST/app a/b/c "a$a63" "a$a253/app"; do
        refuses "a build store's label key $bad" "store.podLabels has the key \"$bad\"" \
            "${on[@]}" --set "$store.namespace=test-store" --set "$store.podLabels.$bad=test-s3" || broken=1
    done
    return "$broken"
}

# A forbidden shape must make the render fail with the refusal's own message.
refuses() {   # refuses <description> <message fragment> <helm args...>
    local what="$1" needle="$2" out rc
    shift 2
    out="$(render values-simple.yaml "$@")"
    rc=$?
    if [ "$rc" -ne 0 ] && printf '%s' "$out" | matches -F -- "$needle"; then
        pass "self-test: the chart refuses $what"
        return 0
    fi
    fail "self-test: the chart did NOT refuse $what (exit $rc): $(printf '%s' "$out" | grep Error | head -1)"
    return 1
}

# A changed copy of the guide must trip check_run_quota_guide, or the check that is named, with that check's own message.
misguides() {   # misguides <what> <message fragment> <sed script> [check function]
    local copy res check="${4:-check_run_quota_guide}"
    copy="$(mktemp)"
    sed -e "$3" "$REPO/deploy/README.md" > "$copy"
    if cmp -s "$REPO/deploy/README.md" "$copy"; then
        fail "self-test: the mutation for $1 changed nothing"
        rm -f "$copy"
        return 1
    fi
    res="$(GUIDE="$copy" "$check")"
    rm -f "$copy"
    if printf '%s\n' "$res" | matches -E "FAIL.*($2)"; then
        pass "self-test: $check catches $1"
        return 0
    fi
    fail "self-test: $check did NOT catch $1"
    return 1
}

# A render of the unchanged chart with these values must trip the named check, with that check's own message.
catches() {   # catches <what> <check function> <message fragment> [helm args...]
    local what="$1" check="$2" frag="$3" out res
    shift 3
    out="$(run_on "$@")"
    res="$("$check" "$out")"
    if printf '%s\n' "$res" | matches -E "FAIL.*($frag)"; then
        pass "self-test: $check catches $what"
        return 0
    fi
    fail "self-test: $check did NOT catch $what: $(printf '%s\n' "$res" | grep -E 'FAIL|Error' | head -2)"
    return 1
}

# A mutated copy of one template must trip the named check, with that check's own message.
breaks() {   # breaks <what> <check function> <message fragment> <template> <sed script> [helm args...]
    local what="$1" check="$2" frag="$3" tmpl="$4" script="$5" copy out res
    shift 5
    copy="$(mktemp -d)"
    cp -R "$CHART" "$copy/spire"
    sed -e "$script" "$copy/spire/$tmpl" > "$copy/spire/$tmpl.new" && mv "$copy/spire/$tmpl.new" "$copy/spire/$tmpl"
    if cmp -s "$CHART/$tmpl" "$copy/spire/$tmpl"; then
        fail "self-test: the mutation for $what changed nothing"
        rm -rf "$copy"
        return 1
    fi
    out="$(RENDER_CHART="$copy/spire" run_on "$@")"
    res="$(RENDER_CHART="$copy/spire" "$check" "$out")"
    rm -rf "$copy"
    if printf '%s\n' "$res" | matches -E "FAIL.*($frag)"; then
        pass "self-test: $check catches $what"
        return 0
    fi
    fail "self-test: $check did NOT catch $what: $(printf '%s\n' "$res" | grep -E 'FAIL|Error' | head -2)"
    return 1
}

if [ "${1:-}" = "--self-test" ]; then
    echo "== self-test: every check must catch its own break =="
    if self_test; then
        echo
        echo "self-test passed"
        exit 0
    fi
    echo
    echo "SELF-TEST FAILED — at least one assertion cannot catch what it claims to"
    exit 1
fi

echo "== rendered manifests =="
check_manifests
echo "== any-cluster values =="
check_any_cluster
echo "== first install on a real cluster =="
check_first_install
echo "== run worker =="
check_run_worker
echo "== in-repo config =="
check_repo_config
echo
if [ "$FAILED" -eq 0 ]; then
    echo "all invariants hold"
    exit 0
fi
echo "INVARIANTS VIOLATED"
exit 1
