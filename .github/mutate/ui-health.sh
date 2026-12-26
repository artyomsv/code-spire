#!/bin/bash
# Docker's own health status of the dashboard image, with the repaired line and with the old one (localhost).
file=spire-ui/Dockerfile
new='CMD wget -qO- http://127.0.0.1:8080/healthz || exit 1' old='CMD wget -qO- http://localhost:8080/healthz || exit 1'
[ "$(grep -cF "$new" $file)" = 1 ] || { echo "RESULT old-line INVALID the new line is not there once"; exit 2; }
docker build -q -t ui:new spire-ui || { echo "FAIL the image does not build"; exit 1; }
sed 's#http://127.0.0.1:8080/healthz#http://localhost:8080/healthz#' $file > /tmp/Dockerfile.old
[ "$(grep -cF "$old" /tmp/Dockerfile.old)" = 1 ] || { echo "RESULT old-line INVALID not changed"; exit 2; }
diff $file /tmp/Dockerfile.old
docker build -q -t ui:old -f /tmp/Dockerfile.old spire-ui || { echo "FAIL the old image does not build"; exit 1; }
# A network of its own, as with Compose: nginx then has a resolver. It asks for no upstream name before a request.
docker network create plain > /dev/null && docker network create --ipv6 --subnet fd00:680::/64 six > /dev/null || exit 2
for net in plain six; do for v in new old; do docker run -d --name "$v-$net" --network $net ui:$v > /dev/null || exit 2; done; done
bad=0
for net in plain six; do for v in new old; do
    c="$v-$net"; status=starting
    # Unhealthy comes after 3 checks, one each 30 s.
    for _ in $(seq 75); do
        status=$(docker inspect -f '{{.State.Health.Status}}' "$c"); [ "$status" = starting ] || break; sleep 2
    done
    echo "STATUS $c $status, running=$(docker inspect -f '{{.State.Running}}' "$c")"
    docker inspect -f '{{range .State.Health.Log}}  exit={{.ExitCode}} {{.Output}}{{end}}' "$c"
    docker exec "$c" sh -c 'grep localhost /etc/hosts; cat /proc/sys/net/ipv6/conf/lo/disable_ipv6; wget -qO- http://127.0.0.1:8080/healthz' | sed 's/^/  /'
    if [ $v = new ]; then
        if [ "$status" = healthy ]; then echo "PASS the repaired line, network $net"; else echo "FAIL the repaired line, network $net: $status"; docker logs "$c" 2>&1 | tail -20; bad=1; fi
    elif [ "$status" = healthy ]; then echo "RESULT old-line-$net SURVIVED"
    elif [ "$status" = unhealthy ]; then echo "RESULT old-line-$net CAUGHT"
    else echo "RESULT old-line-$net UNCLEAR $status"; fi
done; done
exit $bad
