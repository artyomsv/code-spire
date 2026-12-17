#!/bin/sh
# A stand-in for the publisher that pushes, for PushingUnitIT: it says what the publisher pod can see and reach. The real
# one needs a forge; its own work is tested against a real git origin in spire-publisher (EndedHandoffTest).
echo "TEST-arguments $*"
echo "TEST-handoff $(cat /handoff/work 2>/dev/null)"
[ -n "$TEST_WRITE" ] && echo "TEST-credential present"
touch /handoff/forged 2>/dev/null && echo "TEST-handoff-is-writable"
nslookup kubernetes.default.svc.cluster.local >/dev/null 2>&1 && echo "TEST-dns reached"
exit 0
