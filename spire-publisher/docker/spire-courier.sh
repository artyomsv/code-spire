#!/bin/sh
# The sign-in pod's native sidecar: on TERM, seal the sign-in result file to the worker's public key (CourierMain).
exec java -cp '/opt/spire-publisher/lib/*' dev.codespire.publisher.CourierMain "$@"
