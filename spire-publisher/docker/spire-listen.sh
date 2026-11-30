#!/bin/sh
# The Kubernetes arm's cluster self-check: a target that accepts and closes every connection (ListenMain).
exec java -cp '/opt/spire-publisher/lib/*' dev.codespire.publisher.ListenMain "$@"
