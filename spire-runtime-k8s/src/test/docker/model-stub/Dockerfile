# spire-test-model-stub:TEST -- stands in for the model proxy in pod P, so ProxyRecordsIT reads both proxy logs as
# the arm does. It listens on the model proxy's port (the startup probe), prints two fixed lines in the model proxy's
# format, then asks the real egress proxy beside it (spire-egress:8888) for one allowed host and one host that is not
# allowed. Each request is retried until the proxy answers it, since the egress proxy may still be starting. Built
# FROM the locally built spire-test-unit:TEST. The script is written here, not copied, so no checkout can give it
# CRLF line ends.
FROM spire-test-unit:TEST
USER root
RUN printf '%s\n' '#!/bin/sh' \
        'nc -ll -p 8080 -e /bin/true &' \
        'echo "spire-model POST /TEST/model -> 401"' \
        'echo "spire-model GET <refused> -> refused"' \
        'ask() {' \
        '  tries=0' \
        '  while [ "$tries" -lt 30 ]; do' \
        '    printf "CONNECT %s:443 HTTP/1.1\r\nHost: %s:443\r\n\r\n" "$1" "$1" | nc -w 10 spire-egress 8888 | grep -q "^HTTP/" && return 0' \
        '    tries=$((tries + 1))' \
        '    sleep 1' \
        '  done' \
        '}' \
        'ask api.test-vendor.example' \
        'ask test-denied.example' \
        'wait' > /usr/local/bin/spire-test-model-stub \
    && chmod 755 /usr/local/bin/spire-test-model-stub
USER 1001
CMD ["/usr/local/bin/spire-test-model-stub"]
