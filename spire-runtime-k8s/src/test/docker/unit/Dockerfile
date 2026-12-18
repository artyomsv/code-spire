# spire-test-unit:TEST -- the one image the Kubernetes arm's cluster tests run in their pods.
# Alpine ships busybox nc and wget; the user is the same non-root uid the run unit images use.
FROM alpine:3.22
RUN adduser -D -u 1001 unit
COPY --chmod=755 spire-publish.sh /usr/local/bin/spire-publish
COPY --chmod=755 spire-publish.sh /usr/local/bin/spire-publish-held
COPY --chmod=755 spire-publish.sh /usr/local/bin/spire-publish-permitted
COPY --chmod=755 spire-test-site.sh /usr/local/bin/spire-test-site
USER 1001
