#!/usr/bin/env bash
# Builds, checks and publishes the images of tools.json. .github/workflows/tools.yml calls it; `make` also works by hand.
#
#   tools.sh ids                                every id, "base" first, as a JSON list
#   tools.sh make <id>                          build for this machine, check the layer, run it on the base
#   tools.sh plan <all | id...>                 the ids to publish as a JSON list; refuses a tag that exists
#   tools.sh push <id> <digests-dir>            push what `make` built, by digest and with no tag
#   tools.sh publish <digests-dir> <id...>      join both architectures, tag, sign
#   tools.sh catalog                            print check-tools.yaml from the published images
#   tools.sh --self-test                        the order and the refusals, against stubs
#
# `make` leaves the images spire-tools-test-<id>:local. A tag is <version>-<build number>, both from tools.json, so
# running the workflow again cannot put other bytes behind a published tag.
#
# <digests-dir> holds one directory for each build, digest-<id>-<amd64|arm64>, with one file: `digest`.
#
# Needs docker with buildx, and jq; `plan`, `publish` and `catalog` need curl; the last two need cosign.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
tools_json="$here/tools.json"
REGISTRY="${TOOLS_REGISTRY:-ghcr.io/artyomsv}"
SIGNER=https://github.com/artyomsv/code-spire/.github/workflows/tools.yml@refs/heads/master
ISSUER=https://token.actions.githubusercontent.com
ARCHES=(amd64 arm64)

fail() { echo "tools: $*" >&2; exit 1; }

# jq on Windows ends its lines with CR LF.
jqr() { jq -r "$@" | tr -d '\r'; }

# A registry write, tried three times.
retry() {
  local attempt
  for attempt in 1 2 3; do
    if "$@"; then return 0; fi
    if [ "$attempt" -lt 3 ]; then sleep $((attempt * ${TOOLS_RETRY_SLEEP:-5})); fi
  done
  fail "failed three times: $*"
}

# One field of one row; the base is a row too.
field() {
  local value
  value="$(jqr --arg id "$1" "(if \$id == \"base\" then .base else (.tools[] | select(.id == \$id)) end) | $2 // empty" < "$tools_json")"
  [ -n "$value" ] || fail "tools.json has no '$1' with $2"
  printf '%s\n' "$value"
}

ids() { jq -c '["base"] + [.tools[].id]' < "$tools_json"; }

image_of() {
  local tool
  if [ "$1" = base ]; then echo "$REGISTRY/spire-check-base"; return; fi
  tool="$(field "$1" .tool)"
  echo "$REGISTRY/spire-tool-$tool"
}

tag_of() {
  local version build
  version="$(field "$1" .version)"; build="$(field "$1" .build)"
  echo "$version-$build"
}

arch() {
  local machine
  machine="$(docker version --format '{{.Server.Arch}}')"
  case "$machine" in amd64 | arm64) echo "$machine" ;; *) fail "no tool is built for $machine" ;; esac
}

# build <id> <buildx output option...>
build() {
  local id="$1" arch arguments=()
  shift
  if [ "$id" = base ]; then
    docker buildx build --quiet --provenance=false -f "$here/base/Dockerfile" \
      --build-arg "APK_UPGRADE_BUST=${APK_UPGRADE_BUST:-local}" "$@" "$here"
    return
  fi
  arch="$(arch)"
  local name
  for name in TOOL:.tool VERSION:.version LICENCE:.licence "URL:.$arch.url" "SHA256:.$arch.sha256"; do
    arguments+=(--build-arg "${name%%:*}=$(field "$id" "${name#*:}")")
  done
  docker buildx build --quiet --provenance=false -f "$here/$(field "$id" .recipe)/Dockerfile" "${arguments[@]}" "$@" "$here"
}

local_image() { echo "spire-tools-test-$1:local"; }

# The first tool of each kind this one needs, then the tool itself: a list that a person could pick.
stack_of() {
  jqr --arg id "$1" '. as $file | (.tools[] | select(.id == $id)) as $tool
    | ([$tool.needs[] as $kind | first($file.tools[] | select(.kind == $kind)) | .id] + [$id])[]' < "$tools_json"
}

make() {
  local id="$1" part parts=()
  field "$id" .version > /dev/null
  build base --load -t "$(local_image base)" > /dev/null
  if [ "$id" = base ]; then
    # The user is the one the image names, so the command proves that too.
    docker run --rm --name "spire-tools-test-base-$$" --network none --cap-drop ALL --security-opt no-new-privileges \
      "$(local_image base)" sh -c "$(field base .smoke)"
    echo "tools: the base is good"
    return
  fi
  for part in $(stack_of "$id"); do
    build "$part" --load -t "$(local_image "$part")" > /dev/null
    parts+=("$part=$(local_image "$part")")
  done
  bash "$here/check-block.sh" "$id" "$(local_image "$id")"
  bash "$here/check-block.sh" --stacked "$(local_image base)" "${parts[@]}"
}

# exists <id>: prints yes, no or unreadable. Any other answer stops the script, because "the registry is down" must
# never read as "the tag is free".
exists() {
  local image tag path token status login=()
  image="$(image_of "$1")"; tag="$(tag_of "$1")"; path="${image#*/}"
  # From standard input, so the token is in no process list.
  if [ -n "${GHCR_TOKEN:-}" ]; then login=(-K -); fi
  token="$(printf 'user = "x:%s"\n' "${GHCR_TOKEN:-}" \
    | curl -sS --retry 3 "${login[@]}" "https://${image%%/*}/token?service=${image%%/*}&scope=repository:$path:pull" | jqr '.token // empty')" \
    || fail "cannot ask the registry about $image"
  status="$(printf 'header = "Authorization: Bearer %s"\n' "$token" \
    | curl -sS --retry 3 -o /dev/null -w '%{http_code}' -I -K - -H 'Accept: application/vnd.oci.image.index.v1+json' \
      "https://${image%%/*}/v2/$path/manifests/$tag")" || fail "cannot ask the registry about $image:$tag"
  case "$status" in
    200) echo yes ;;
    404) echo no ;;
    401 | 403) echo unreadable ;;
    *) fail "the registry answered $status for $image:$tag" ;;
  esac
}

plan() {
  local all id wanted answer
  all="$(ids | jqr '.[]')"
  if [ "$*" = all ]; then wanted="$all"; else wanted="$(printf '%s\n' "$@" | sort -u)"; fi
  for id in $wanted; do
    grep -qxF -- "$id" <<< "$all" || fail "tools.json has no '$id'"
  done
  for id in $all; do
    answer="$(exists "$id")"
    if grep -qxF -- "$id" <<< "$wanted"; then
      case "$answer" in
        yes) fail "$(image_of "$id"):$(tag_of "$id") exists. A published image is never replaced: raise \"build\" in tools.json" ;;
        # GHCR answers so for a package that nobody has made yet. publish asks again before it writes the tag.
        unreadable) echo "tools: $(image_of "$id") cannot be read, so it is taken as a new package" >&2 ;;
      esac
    elif [ "$answer" != yes ]; then
      fail "$(image_of "$id"):$(tag_of "$id") is not published and not in this run, so the catalog would be incomplete"
    fi
  done
  jq -nc '$ARGS.positional' --args $wanted | tr -d '\r'
}

is_digest() { [[ "$1" =~ ^sha256:[0-9a-f]{64}$ ]]; }

push() {
  local id="$1" dir="$2" image digest built pushed
  image="$(image_of "$id")"
  # The builder still has every step of `make`, so this writes the same layers; the comparison below proves it.
  build "$id" --metadata-file "$dir/metadata.json" \
    --output "type=image,name=$image,push-by-digest=true,name-canonical=true,push=true" > /dev/null
  digest="$(jqr '."containerimage.digest" // empty' < "$dir/metadata.json")"
  is_digest "$digest" || fail "the build of $id reported no digest: '$digest'"
  built="$(docker image inspect --format '{{json .RootFS.Layers}}' "$(local_image "$id")" | jq -c .)"
  pushed="$(docker buildx imagetools inspect "$image@$digest" --format '{{json .Image}}' | jq -c .rootfs.diff_ids)"
  [ -n "$built" ] && [ "$built" = "$pushed" ] || fail "$image@$digest does not hold the layers that were checked"
  mkdir -p "$dir/digest-$id-$(arch)"
  echo "$digest" > "$dir/digest-$id-$(arch)/digest"
  rm "$dir/metadata.json"
  echo "tools: $image@$digest"
}

# The index digest of a reference, after checking that it holds both architectures.
index_of() {
  local manifest index platforms
  manifest="$(docker buildx imagetools inspect "$1" --format '{{json .Manifest}}')" || fail "cannot read $1"
  index="$(jqr .digest <<< "$manifest")"
  is_digest "$index" || fail "$1 has no index digest"
  platforms="$(jqr '[.manifests[]?.platform | select(.os == "linux") | .architecture] | sort | join(",")' <<< "$manifest")"
  [ "$platforms" = amd64,arm64 ] || fail "$1 holds '$platforms', not amd64 and arm64"
  echo "$index"
}

publish() {
  local dir="$1" id arch image reference index digests found
  shift
  # Every digest first, so that a missing build stops the run before any tag.
  for id in "$@"; do
    for arch in "${ARCHES[@]}"; do
      is_digest "$(cat "$dir/digest-$id-$arch/digest" 2> /dev/null)" || fail "$id has no $arch digest"
    done
  done
  for id in "$@"; do
    image="$(image_of "$id")"; reference="$image:$(tag_of "$id")"
    digests="$(cat "$dir/digest-$id-amd64/digest" "$dir/digest-$id-arm64/digest" | sort)"
    case "$(exists "$id")" in
      no)
        retry docker buildx imagetools create -t "$reference" \
          "$image@$(cat "$dir/digest-$id-amd64/digest")" "$image@$(cat "$dir/digest-$id-arm64/digest")" ;;
      yes)
        # This job ran before and stopped after the tag. Other bytes behind the tag are refused.
        found="$(docker buildx imagetools inspect "$reference" --format '{{json .Manifest}}' | jqr '.manifests[]?.digest' | sort)"
        [ "$found" = "$digests" ] || fail "$reference exists with other content. It is not replaced" ;;
      *) fail "$reference cannot be read, so nothing says that the tag is free" ;;
    esac
    index="$(index_of "$reference")"
    retry cosign sign --yes "$image@$index"
    echo "tools: $reference = $index"
  done
}

# Only images that this workflow signed on master go into the catalog, also when an earlier run published them.
catalog() {
  local id image index digests='{}'
  for id in $(ids | jqr '.[]'); do
    image="$(image_of "$id")"
    index="$(index_of "$image:$(tag_of "$id")")"
    cosign verify --certificate-identity "$SIGNER" --certificate-oidc-issuer "$ISSUER" "$image@$index" > /dev/null \
      || fail "$image@$index is not signed by tools.yml on master"
    digests="$(jq -c --arg id "$id" --arg image "$image@$index" '. + {($id): $image}' <<< "$digests")"
  done
  print_catalog "$digests"
}

# A JSON value is a YAML value, so every value is printed as JSON and nothing needs a rule for quotes.
print_catalog() {
  sed -n '/^#/p;/^#/!q' "$here/../../spire-check-tools/src/main/resources/check-tools.yaml" | tr -d '\r'
  jqr --argjson images "$1" '
    "base: \($images.base)", "tools:",
    (.tools[] |
      "  - id: \(.id)", "    label: \(.label | @json)", "    group: \(.group)", "    kind: \(.kind)",
      (if .needs == [] then empty else "    needs: \(.needs | @json)" end),
      "    image: \($images[.id])", "    path: \(.path | @json)",
      (if .environment == {} then empty else "    environment: \(.environment | @json)" end),
      (if .fault then "    fault: \(.fault | @json)" else empty end))' < "$tools_json"
}

# Stubs for docker, curl and cosign that record each call.
self_test() {
  local work id arch all
  work="$(mktemp -d)"
  trap 'rm -rf "$work"' RETURN
  mkdir "$work/bin"
  cat > "$work/bin/curl" << 'STUB'
#!/usr/bin/env bash
cat > /dev/null
url="${*: -1}"
if [[ "$url" == */token* ]]; then echo '{"token":"TEST"}'; exit 0; fi
echo "curl $url" >> "$STUB_LOG"
if [[ " $STUB_PUBLISHED " == *" ${url##*/v2/} "* ]]; then printf 200; else printf '%s' "${STUB_ABSENT:-404}"; fi
STUB
  cat > "$work/bin/docker" << 'STUB'
#!/usr/bin/env bash
echo "docker $*" >> "$STUB_LOG"
if [ "$3" = inspect ]; then
  printf '{"digest":"sha256:%064d","manifests":[' 9; separator=
  for arch in ${STUB_ARCHES:-amd64 arm64}; do
    if [ "$arch" = amd64 ]; then digest="${STUB_AMD64:-1}"; else digest=2; fi
    printf '%s{"digest":"sha256:%064d","platform":{"os":"linux","architecture":"%s"}}' "$separator" "$digest" "$arch"; separator=,
  done
  echo ']}'
fi
STUB
  cat > "$work/bin/cosign" << 'STUB'
#!/usr/bin/env bash
echo "cosign $*" >> "$STUB_LOG"
if [ "$1" = verify ] && [ -n "${STUB_UNSIGNED:-}" ]; then exit 1; fi
STUB
  chmod +x "$work/bin"/*

  run() { # run <case> <ok|the words of the refusal> <arguments...>
    local name="$1" expect="$2" status=0
    shift 2
    export STUB_LOG="$work/$name.log"; : > "$STUB_LOG"
    PATH="$work/bin:$PATH" TOOLS_REGISTRY=reg.test/o TOOLS_RETRY_SLEEP=0 bash "$0" "$@" > "$work/$name.out" 2>&1 || status=$?
    if [ "$expect" = ok ]; then
      [ "$status" -eq 0 ] || { cat "$work/$name.out"; fail "self-test $name: refused, expected success"; }
    else
      [ "$status" -ne 0 ] || fail "self-test $name: succeeded, expected a refusal"
      grep -qF -- "$expect" "$work/$name.out" || { cat "$work/$name.out"; fail "self-test $name: refused for another reason"; }
    fi
    echo "  $name: as expected"
  }
  silent() { ! grep -qE "$2" "$work/$1.log" || fail "self-test $1: called '$2'"; }
  published() { # the paths of every tag but the ones named
    local id image
    for id in $all; do
      case " $* " in *" $id "*) ;; *) image="$(image_of "$id")"; printf '%s ' "o/${image##*/}/manifests/$(tag_of "$id")" ;; esac
    done
  }
  all="$(ids | jqr '.[]')"

  # plan: nothing is published yet; one tool is new; a tag exists; the registry gives no clear answer.
  STUB_PUBLISHED='' run plan-all ok plan all
  [ "$(tail -1 "$work/plan-all.out")" = "$(ids | tr -d '\r')" ] || fail "self-test plan-all: not every id"
  STUB_PUBLISHED='' STUB_ABSENT=403 run plan-new-packages ok plan all
  STUB_PUBLISHED="$(published jdk21)" run plan-one ok plan jdk21
  [ "$(tail -1 "$work/plan-one.out")" = '["jdk21"]' ] || fail "self-test plan-one: not only jdk21"
  STUB_PUBLISHED="$(published)" run plan-exists 'exists. A published image is never replaced' plan jdk21
  STUB_PUBLISHED="$(published jdk21 yarn4)" run plan-incomplete 'the catalog would be incomplete' plan jdk21
  STUB_PUBLISHED='' STUB_ABSENT=500 run plan-down 'the registry answered 500' plan all
  STUB_PUBLISHED='' run plan-unknown "has no 'jdk1'" plan jdk1

  for id in jdk21 yarn4; do
    for arch in 1:amd64 2:arm64; do
      mkdir -p "$work/digests/digest-$id-${arch#*:}"
      printf 'sha256:%064d\n' "${arch%%:*}" > "$work/digests/digest-$id-${arch#*:}/digest"
    done
  done

  # publish: joins the two digests, then signs the index and not the tag.
  STUB_PUBLISHED='' run publish ok publish "$work/digests" jdk21 yarn4
  local jdk
  jdk="reg.test/o/spire-tool-jdk"
  grep -qxF "docker buildx imagetools create -t $jdk:$(tag_of jdk21) $jdk@sha256:$(printf '%064d' 1) $jdk@sha256:$(printf '%064d' 2)" \
    "$work/publish.log" || fail "self-test publish: jdk21 was not joined from both digests"
  [ "$(grep -c "^cosign sign --yes reg.test/o/spire-tool-[a-z]*@sha256:$(printf '%064d' 9)$" "$work/publish.log")" -eq 2 ] \
    || fail "self-test publish: not every index was signed by its digest"
  # The job runs again after the tag was written: the same content is signed, and no tag is written.
  STUB_PUBLISHED="$(published)" run publish-again ok publish "$work/digests" jdk21
  silent publish-again 'imagetools create'
  STUB_PUBLISHED="$(published)" STUB_AMD64=3 run publish-other 'exists with other content' publish "$work/digests" jdk21
  silent publish-other 'imagetools create|cosign'
  STUB_PUBLISHED='' STUB_ABSENT=403 run publish-unreadable 'nothing says that the tag is free' publish "$work/digests" jdk21
  silent publish-unreadable 'imagetools create|cosign'
  STUB_PUBLISHED='' STUB_ARCHES=amd64 run publish-one-platform 'not amd64 and arm64' publish "$work/digests" jdk21
  silent publish-one-platform cosign
  rm "$work/digests/digest-yarn4-arm64/digest"
  STUB_PUBLISHED='' run publish-half 'yarn4 has no arm64 digest' publish "$work/digests" jdk21 yarn4
  silent publish-half .

  # catalog: one entry for each tool, each by digest; an unsigned image is refused.
  STUB_PUBLISHED="$(published)" run catalog ok catalog
  [ "$(grep -c "^    image: reg.test/o/spire-tool-[a-z]*@sha256:$(printf '%064d' 9)$" "$work/catalog.out")" -eq "$(($(wc -w <<< "$all") - 1))" ] \
    || fail "self-test catalog: not every tool has an image by digest"
  STUB_PUBLISHED="$(published)" STUB_UNSIGNED=1 run catalog-unsigned 'is not signed by tools.yml on master' catalog
  echo "tools.sh self-test passed"
}

usage() { sed -n '4,10s/^#   //p' "$0" >&2; exit 1; }

case "${1:-}" in
  ids) ids | tr -d '\r' ;;
  make) [ $# -eq 2 ] || usage; make "$2" ;;
  plan) [ $# -ge 2 ] || usage; shift; plan "$@" ;;
  push) [ $# -eq 3 ] || usage; push "$2" "$3" ;;
  publish) [ $# -ge 3 ] || usage; shift; publish "$@" ;;
  catalog) catalog ;;
  --self-test) self_test ;;
  *) usage ;;
esac
