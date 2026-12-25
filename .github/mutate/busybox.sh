#!/bin/bash
# The drain script as process 1 in the base image of the run worker: a signal beside or after the answer.
image=$(sed -n 's/^FROM \(.*-alpine\)$/\1/p' Dockerfile | tail -1)
docker pull -q "$image" || exit 2
docker run --rm "$image" sh -c 'readlink -f /bin/sh; busybox | head -1'
bad=0
# name, signal, answer ("" is none), wait for the clean-up, wanted code, wanted text ("" is not checked)
one() {
    local c="drain-$RANDOM$RANDOM" code text
    docker run -d --name "$c" -u 1001:1001 -v "$PWD/deploy/run-worker/spire-drain.sh:/spire-drain:ro" "$image" sh -c '
        mkdir -m 700 /tmp/spire-drain /tmp/bin
        if [ "$1" = clean ]; then
            printf "#!/bin/sh\ntouch /tmp/begun\nsleep 2\nexec /bin/rm \"\$@\"\n" > /tmp/bin/rm; chmod 755 /tmp/bin/rm
            export PATH="/tmp/bin:$PATH"
        fi
        exec /bin/sh /spire-drain 60' sh "$4" > /dev/null || { echo "FAIL $1: no container"; bad=1; return; }
    timeout 40 docker exec "$c" sh -c '
        until [ -e /tmp/spire-drain/spire-drain.*/ask ]; do sleep 0.1; done
        d=$(echo /tmp/spire-drain/spire-drain.*); mv "$d/ask" "$d/taken"
        if [ -n "$2" ]; then echo "$2" > /tmp/answer; mv /tmp/answer "$d/answer"; fi
        if [ "$3" = clean ]; then until [ -e /tmp/begun ]; do sleep 0.1; done; fi
        kill -"$1" 1' sh "$2" "$3" "$4" || { echo "FAIL $1: the signal was not sent"; bad=1; }
    code=$(timeout 90 docker wait "$c"); text=$(docker logs "$c" 2>&1)
    if [ "$code" = "$5" ] && { [ -z "$6" ] || [ "$text" = "$6" ]; }; then echo "PASS $1 ($2): exit $code, '$text'"
    else echo "FAIL $1 ($2): exit $code, wanted $5, '$text'"; bad=1; fi
    docker rm -f "$c" > /dev/null
}
said='the run worker has drained: nothing is left'
for s in TERM INT HUP QUIT; do
    one "signal right after drained" $s drained no 0 "$said"
    one "signal during the clean-up" $s drained clean 0 ""
done
one "control: no answer" TERM "" no 143 ""
one "control: another answer" INT "TEST cannot" no 130 ""
exit $bad
