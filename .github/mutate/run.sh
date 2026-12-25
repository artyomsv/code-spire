#!/bin/bash
# Runs Gradle; tries again only when a repository refused a download for its rate limit.
for try in 1 2 3; do
  ./gradlew "$@" --continue --no-daemon --console=plain 2>&1 | tee /tmp/gradle.log
  code=${PIPESTATUS[0]}
  [ "$code" -eq 0 ] && break
  grep -q "status code 429" /tmp/gradle.log || break
  echo "RETRY $try: a repository answered 429"; sleep 90
done
grep -E "error: |> Task .* FAILED" /tmp/gradle.log | sort -u | sed 's/^/SUMMARY /'
node .github/mutate/sum.mjs
echo "EXIT $code"
exit "$code"
