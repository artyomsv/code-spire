#!/bin/bash
# Runs Gradle; tries again only when a download failed.
for try in 1 2 3 4 5 6; do
  ./gradlew "$@" --continue --no-daemon --console=plain 2>&1 | tee /tmp/gradle.log
  code=${PIPESTATUS[0]}
  [ "$code" -eq 0 ] && break
  grep -qE "Received status code (403|429|5[0-9][0-9])|Could not (GET|HEAD) '|Could not resolve all|Plugin \[id: .* was not found|Exception in thread \"main\" java\.(io|net)" /tmp/gradle.log || break
  echo "RETRY $try: a download failed"; sleep $((60 * try))
done
grep -E "error: |> Task .* FAILED" /tmp/gradle.log | sort -u | sed 's/^/SUMMARY /'
node .github/mutate/sum.mjs
echo "EXIT $code"
exit "$code"
