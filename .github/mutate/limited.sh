#!/bin/bash
# limited.sh <seconds> <command...>: ends the command after that time, with a thread dump of the test process. Exit 124 then.
limit=$1; shift
"$@" & pid=$!
for ((s = 0; s < limit; s++)); do
  kill -0 "$pid" 2>/dev/null || { wait "$pid"; exit $?; }
  sleep 1
done
kill -0 "$pid" 2>/dev/null || { wait "$pid"; exit $?; }
mkdir -p dumps
for test in $(pgrep -f GradleWorkerMain); do timeout 30 "$JAVA_HOME/bin/jstack" -l "$test" > "dumps/$test.txt" 2>&1; done
pkill -9 -f GradleWorkerMain; sleep 15
kill "$pid" 2>/dev/null; sleep 2; kill -9 "$pid" 2>/dev/null
exit 124
