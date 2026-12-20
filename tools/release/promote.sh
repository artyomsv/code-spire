#!/usr/bin/env bash
# Promotes the images release.yml built: joins each image's two architecture digests into one index,
# signs every index, and, as a separate command run after the GitHub release exists, moves :latest.
#
#   promote.sh check   <digests-dir>            the digests pair up; changes nothing
#   promote.sh promote <digests-dir> <version>  check, then join into :<version> and sign; never :latest
#   promote.sh latest  <digests-dir> <version> <published-file>
#                                               point :latest at each image's :<version> index, only when
#                                               <version> is the highest vX.Y.Z tag in <published-file>
#                                               (the published GitHub releases, one tag per line)
#   promote.sh --self-test                      the checks and the order, against stubs
#
# <digests-dir> holds one directory per build leg, named digest-<image>-<amd64|arm64>, each with two
# files: `digest` (sha256:<64 hex>) and `total` (the number of images in the build matrix, from the
# leg's strategy.job-total).
#
# Order, so a failure part-way leaves nothing an operator would pull by mistake:
#   1. check every pair before any registry write;
#   2. join each image into an index tagged :<version> only (a version is not in use until its GitHub
#      release exists) and confirm the index holds both architectures;
#   3. sign every index;
#   4. `latest`, run by release.yml only after the GitHub release is published: point :latest at each
#      :<version> index, after checking it still holds both architectures.
# Every step can be repeated: re-running the job after a failure does the same writes again. Each
# registry write is tried three times. Moving :latest is one write per image, so it cannot be atomic:
# when one image cannot be moved, `latest` points the images it already moved back at their previous
# :latest index and fails, so a failure leaves the previous release on :latest wherever it can.
set -euo pipefail

REGISTRY="${PROMOTE_REGISTRY:-ghcr.io/artyomsv}"
ARCHES=(amd64 arm64)

fail() { echo "promote: $*" >&2; exit 1; }

# A registry write, tried three times; returns its status.
attempt3() {
  local attempt
  for attempt in 1 2 3; do
    if "$@"; then return 0; fi
    if [ "$attempt" -lt 3 ]; then sleep $(( attempt * ${PROMOTE_RETRY_SLEEP:-5} )); fi
  done
  return 1
}

# A registry write, tried three times; the script fails when all three do.
retry() {
  attempt3 "$@" || fail "failed three times: $*"
}

# Prints the image names, one per line, after checking that every image has a valid digest for each
# architecture and that the number of images is the matrix's own count.
check_pairs() {
  local dir="$1" totals expected leg name arch file
  [ -d "$dir" ] || fail "no digests directory: $dir"
  totals="$(cat "$dir"/digest-*/total 2>/dev/null | sort -u)" || true
  [ -n "$totals" ] || fail "no leg recorded the matrix size"
  [ "$(printf '%s\n' "$totals" | wc -l)" -eq 1 ] || fail "the legs disagree about the matrix size: $(echo $totals)"
  expected="$totals"
  [[ "$expected" =~ ^[1-9][0-9]*$ ]] || fail "matrix size is not a number: $expected"

  local names=()
  for leg in "$dir"/digest-*; do
    leg="$(basename "$leg")"
    name="${leg#digest-}"
    arch="${name##*-}"
    name="${name%-*}"
    case " ${ARCHES[*]} " in *" $arch "*) ;; *) fail "unknown architecture in $leg" ;; esac
    for arch in "${ARCHES[@]}"; do
      file="$dir/digest-$name-$arch/digest"
      [[ "$(cat "$file" 2>/dev/null)" =~ ^sha256:[0-9a-f]{64}$ ]] || fail "$name has no $arch digest, or it is not a sha256 digest"
    done
    names+=("$name")
  done
  local unique
  unique="$(printf '%s\n' "${names[@]}" | sort -u)"
  [ "$(printf '%s\n' "$unique" | wc -l)" -eq "$expected" ] \
    || fail "$(printf '%s\n' "$unique" | wc -l) images have digests, the matrix has $expected"
  printf '%s\n' "$unique"
}

# The index digest a tag names, after checking that it holds both architectures.
index_of() {
  local ref="$1" manifest index platforms
  manifest="$(docker buildx imagetools inspect "$ref" --format '{{json .Manifest}}')" || fail "cannot read $ref"
  index="$(jq -r .digest <<<"$manifest")"
  [[ "$index" =~ ^sha256:[0-9a-f]{64}$ ]] || fail "$ref has no index digest"
  platforms="$(jq -r '[.manifests[].platform | select(.os == "linux") | .architecture] | sort | unique | join(",")' <<<"$manifest")"
  [ "$platforms" = "amd64,arm64" ] || fail "$ref holds '$platforms', not amd64 and arm64"
  echo "$index"
}

promote() {
  local dir="$1" version="$2" names name image
  names="$(check_pairs "$dir")"
  declare -A indexes=()

  for name in $names; do
    image="$REGISTRY/$name"
    retry docker buildx imagetools create -t "$image:$version" \
      "$image@$(cat "$dir/digest-$name-amd64/digest")" \
      "$image@$(cat "$dir/digest-$name-arm64/digest")"
    indexes[$name]="$(index_of "$image:$version")"
  done

  for name in $names; do
    retry cosign sign --yes "$REGISTRY/$name@${indexes[$name]}"
  done

  for name in $names; do
    echo "$REGISTRY/$name:$version = ${indexes[$name]}"
  done
}

latest() {
  local dir="$1" version="$2" published="$3" names name newest moved=() m
  [ -f "$published" ] || fail "no list of published releases: $published"
  newest="$( { sed -n 's/^v\([0-9]*\.[0-9]*\.[0-9]*\)$/\1/p' "$published"; echo "$version"; } | sort -V | tail -1)"
  if [ "$newest" != "$version" ]; then
    echo "v${newest} is published and newer than v${version}: :latest stays where it is"
    return 0
  fi
  names="$(check_pairs "$dir")"
  declare -A indexes=() previous=()
  for name in $names; do
    indexes[$name]="$(index_of "$REGISTRY/$name:$version")"
    previous[$name]="$(docker buildx imagetools inspect "$REGISTRY/$name:latest" --format '{{json .Manifest}}' 2>/dev/null \
                       | jq -r '.digest // empty')" || previous[$name]=""
  done
  for name in $names; do
    if attempt3 docker buildx imagetools create -t "$REGISTRY/$name:latest" "$REGISTRY/$name@${indexes[$name]}"; then
      moved+=("$name")
      continue
    fi
    echo "promote: :latest could not move for $name; restoring the images already moved" >&2
    for m in "${moved[@]}"; do
      if [ -n "${previous[$m]}" ]; then
        attempt3 docker buildx imagetools create -t "$REGISTRY/$m:latest" "$REGISTRY/$m@${previous[$m]}" \
          || echo "promote: could not restore $REGISTRY/$m:latest to ${previous[$m]}" >&2
      fi
    done
    fail ":latest did not move to v${version}; re-run the latest step"
  done
}

# Stubs for docker and cosign that record each call, and a digest tree built to order.
self_test() {
  local work
  work="$(mktemp -d)"
  trap 'rm -rf "$work"' RETURN
  mkdir -p "$work/bin"
  cat > "$work/bin/docker" <<'STUB'
#!/usr/bin/env bash
echo "docker $*" >> "$PROMOTE_LOG"
if [ -n "${PROMOTE_STUB_FAIL_MATCH:-}" ] && [[ "$*" == *"$PROMOTE_STUB_FAIL_MATCH"* ]]; then exit 1; fi
if [ "$2" = "imagetools" ] && [ "$3" = "inspect" ]; then
  arches="${PROMOTE_STUB_ARCHES:-amd64 arm64}"
  # :latest names the previous release (digest 2), a version tag the new one (digest 1).
  if [[ "$4" == *:latest ]]; then n=2; else n=1; fi
  printf '{"digest":"sha256:%064d","manifests":[' "$n"
  sep=""
  for a in $arches; do printf '%s{"platform":{"os":"linux","architecture":"%s"}}' "$sep" "$a"; sep=","; done
  printf ',{"platform":{"os":"unknown","architecture":"unknown"}}]}\n'
fi
STUB
  cat > "$work/bin/cosign" <<'STUB'
#!/usr/bin/env bash
echo "cosign $*" >> "$PROMOTE_LOG"
if [ -n "${PROMOTE_STUB_FAIL_ONCE:-}" ] && [ ! -e "$PROMOTE_STUB_FAIL_ONCE" ]; then
  : > "$PROMOTE_STUB_FAIL_ONCE"; exit 1
fi
STUB
  chmod +x "$work/bin/docker" "$work/bin/cosign"

  leg() { # leg <dir> <image> <arch> <total>
    mkdir -p "$1/digest-$2-$3"
    printf 'sha256:%064d\n' "$(( ${#2} + ${#3} ))" > "$1/digest-$2-$3/digest"
    echo "$4" > "$1/digest-$2-$3/total"
  }
  run() { # run <case> <expect ok|fail> <args...>; the calls go to $work/<case>.log
    local name="$1" expect="$2"; shift 2
    export PROMOTE_LOG="$work/$name.log"; : > "$PROMOTE_LOG"
    if PATH="$work/bin:$PATH" PROMOTE_REGISTRY=reg.test PROMOTE_RETRY_SLEEP=0 bash "$0" "$@" > "$work/$name.out" 2>&1; then
      [ "$expect" = ok ] || { cat "$work/$name.out"; fail "self-test $name: succeeded, expected a refusal"; }
    else
      [ "$expect" = fail ] || { cat "$work/$name.out"; fail "self-test $name: refused, expected success"; }
    fi
  }
  calls() { wc -l < "$work/$1.log" | tr -d ' '; }

  # A whole set: both images joined with both digests, all joined before any signature, and never
  # :latest from promote.
  local whole="$work/whole"
  leg "$whole" spire-a amd64 2; leg "$whole" spire-a arm64 2
  leg "$whole" spire-b amd64 2; leg "$whole" spire-b arm64 2
  run whole ok promote "$whole" 1.2.3
  local log="$work/whole.log" amd arm
  amd="$(cat "$whole/digest-spire-a-amd64/digest")"; arm="$(cat "$whole/digest-spire-a-arm64/digest")"
  grep -qxF "docker buildx imagetools create -t reg.test/spire-a:1.2.3 reg.test/spire-a@$amd reg.test/spire-a@$arm" "$log" \
    || fail "self-test whole: spire-a was not joined from both digests"
  [ "$(grep -c '^cosign sign --yes ' "$log")" -eq 2 ] || fail "self-test whole: not every index was signed"
  [ "$(grep -c ':latest' "$log")" -eq 0 ] || fail "self-test whole: promote moved :latest"
  local last_version
  last_version="$(grep -n ':1.2.3 reg.test' "$log" | tail -1 | cut -d: -f1)"
  [ "$last_version" -lt "$(grep -n '^cosign sign' "$log" | head -1 | cut -d: -f1)" ] \
    || fail "self-test whole: an index was signed before every image was joined"

  # latest points :latest at each image's :<version> index, and writes nothing else.
  printf 'v1.2.2\nv1.2.3\ndry-run-x\n' > "$work/published-older"
  run latest ok latest "$whole" 1.2.3 "$work/published-older"
  [ "$(grep -c '^docker buildx imagetools create -t reg.test/spire-[ab]:latest reg.test/spire-[ab]@sha256:' "$work/latest.log")" -eq 2 ] \
    || fail "self-test latest: :latest did not move for both images"
  [ "$(grep -c '^cosign\|:1.2.3 reg.test' "$work/latest.log")" -eq 0 ] || fail "self-test latest: latest wrote more than :latest"

  # latest refuses a version whose index lost an architecture, before any write.
  PROMOTE_STUB_ARCHES=amd64 run latestone fail latest "$whole" 1.2.3 "$work/published-older"
  [ "$(grep -c 'imagetools create' "$work/latestone.log")" -eq 0 ] || fail "self-test latestone: moved :latest to an amd64-only index"

  # A newer published release keeps :latest where it is, so a re-run of an older release never rolls back.
  printf 'v1.2.3\nv1.3.0\n' > "$work/published-newer"
  run older ok latest "$whole" 1.2.3 "$work/published-newer"
  [ "$(calls older)" -eq 0 ] || fail "self-test older: touched the registry although v1.3.0 is published"

  # One image's :latest cannot move: the ones already moved go back to their previous index.
  PROMOTE_STUB_FAIL_MATCH="spire-b:latest reg.test" run rollback fail latest "$whole" 1.2.3 "$work/published-older"
  grep -qxF "docker buildx imagetools create -t reg.test/spire-a:latest reg.test/spire-a@sha256:$(printf '%064d' 2)" "$work/rollback.log" \
    || fail "self-test rollback: spire-a:latest was not restored to its previous index"

  # A missing arm64 leg: refused before any registry write.
  local half="$work/half"
  leg "$half" spire-a amd64 2; leg "$half" spire-a arm64 2; leg "$half" spire-b amd64 2
  run half fail promote "$half" 1.2.3
  [ "$(calls half)" -eq 0 ] || fail "self-test half: wrote to the registry with a digest missing"

  # An image missing both legs: the matrix count catches it.
  local short="$work/short"
  leg "$short" spire-a amd64 2; leg "$short" spire-a arm64 2
  run short fail promote "$short" 1.2.3
  [ "$(calls short)" -eq 0 ] || fail "self-test short: wrote to the registry with an image missing"

  # A digest that is not a digest.
  local bad="$work/bad"
  leg "$bad" spire-a amd64 1; leg "$bad" spire-a arm64 1
  echo "sha256:short" > "$bad/digest-spire-a-arm64/digest"
  run bad fail promote "$bad" 1.2.3
  [ "$(calls bad)" -eq 0 ] || fail "self-test bad: wrote to the registry with a malformed digest"

  # An index that came out amd64-only: refused before anything is signed.
  PROMOTE_STUB_ARCHES=amd64 run oneplatform fail promote "$whole" 1.2.3
  [ "$(grep -c '^cosign' "$work/oneplatform.log")" -eq 0 ] || fail "self-test oneplatform: signed an amd64-only index"

  # A registry write that fails once is tried again, and the promotion completes.
  PROMOTE_STUB_FAIL_ONCE="$work/failed-once" run flaky ok promote "$whole" 1.2.3
  [ "$(grep -c '^cosign sign --yes ' "$work/flaky.log")" -eq 3 ] || fail "self-test flaky: the failed signature was not tried again"

  # check changes nothing.
  run checkonly ok check "$whole"
  [ "$(calls checkonly)" -eq 0 ] || fail "self-test checkonly: check wrote to the registry"

  echo "promote.sh self-test: 11 cases passed"
}

case "${1:-}" in
  check) [ $# -eq 2 ] || fail "usage: promote.sh check <digests-dir>"; check_pairs "$2" > /dev/null; echo "the digests pair up" ;;
  promote) [ $# -eq 3 ] || fail "usage: promote.sh promote <digests-dir> <version>"; promote "$2" "$3" ;;
  latest) [ $# -eq 4 ] || fail "usage: promote.sh latest <digests-dir> <version> <published-file>"; latest "$2" "$3" "$4" ;;
  --self-test) self_test ;;
  *) fail "usage: promote.sh check|promote|latest|--self-test" ;;
esac
