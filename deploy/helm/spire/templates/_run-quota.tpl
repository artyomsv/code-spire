{{- /*
How many runs of one lane the run worker does at once: a whole number of at least 1. Called with a dict of
key (the value's name under runWorker) and value.
*/ -}}
{{- define "spire.runWorker.slots" -}}
{{- $slots := toString .value -}}
{{- if not (regexMatch "^[1-9][0-9]{0,5}$" $slots) -}}
{{- fail (printf "runWorker.%s is %q; it must be a whole number of at least 1." .key $slots) -}}
{{- end -}}
{{- $slots -}}
{{- end -}}

{{- /*
A Kubernetes quantity as a whole number: a count, millicores ("2", "500m") or Mi ("5Gi", "512Mi"). Empty for any other
form, and then nothing is compared with it.
*/ -}}
{{- define "spire.quantity.count" -}}
{{- if regexMatch "^[0-9]{1,9}$" . -}}{{- atoi . -}}{{- end -}}
{{- end -}}
{{- define "spire.quantity.cpuMillis" -}}
{{- if regexMatch "^[0-9]{1,6}$" . -}}{{- mul (atoi .) 1000 -}}
{{- else if regexMatch "^[0-9]{1,9}m$" . -}}{{- trimSuffix "m" . | atoi -}}{{- end -}}
{{- end -}}
{{- define "spire.quantity.memoryMi" -}}
{{- if regexMatch "^[0-9]{1,6}Gi$" . -}}{{- mul (trimSuffix "Gi" . | atoi) 1024 -}}
{{- else if regexMatch "^[0-9]{1,9}Mi$" . -}}{{- trimSuffix "Mi" . | atoi -}}{{- end -}}
{{- end -}}

{{- /*
What a pod with an agent requests of one resource (files/unit-sizes.yaml has the formula). Called with a dict of pod,
resource (cpuMillis or memoryMi) and agent, the agent's request as a whole number.
*/ -}}
{{- define "spire.runQuota.agentPodRequest" -}}
{{- $agent := min (atoi .agent) (index .pod.agentLimits .resource) -}}
{{- max (index .pod.leastRequests .resource) (add $agent (index .pod.besideAgent .resource)) -}}
{{- end -}}

{{- /*
Refuses a run namespace's quota that cannot hold every slot at work, and names each key that is too small with the
smallest value that fits. It renders nothing.

What is counted: one unit for each review slot and each build slot, and one seat sign-in. Every unit counts as a unit pod
with a publisher sidecar, a proxy pod and a web pod. Only a run that writes code may have a web pod, and that run has no
sidecar, so this is a little more than needed.

What is not counted:
- The gate and publisher pod of a run in its slot, and a check's pods. They come after the agent's pod and are no larger.
- The self-check's four pods. They run only when the worker starts, before it takes a run.
- The publisher pod of an approved delivery (requests 100m and 256Mi, limits 1 CPU and 2Gi). It takes no slot, so it can
  run beside a full house. The default quota has room for one; a quota of exactly the smallest values may not.
- The claims of builds that wait or failed. A build slot counts two claims: the build's work, of disk.size,
  and the copy its checks run on, of checkDiskMi. With the build lane off there are no build slots.
*/ -}}
{{- define "spire.runQuota.check" -}}
{{- $sizes := .Files.Get "files/unit-sizes.yaml" | fromYaml -}}
{{- $runs := .Values.runWorker.runs -}}
{{- $reviews := include "spire.runWorker.slots" (dict "key" "reviewConcurrency" "value" .Values.runWorker.reviewConcurrency) | atoi -}}
{{- $builds := include "spire.runWorker.slots" (dict "key" "buildConcurrency" "value" .Values.runWorker.buildConcurrency) | atoi -}}
{{- if ne (toString .Values.runWorker.buildLane) "on" -}}
{{- $builds = 0 -}}
{{- end -}}
{{- $units := add $reviews $builds -}}
{{- $needs := list (dict "key" "pods" "kind" "count" "need" (add (mul 3 $units) 1)) -}}
{{- range $name, $resource := dict "cpu" "cpuMillis" "memory" "memoryMi" -}}
{{- $agent := include (printf "spire.quantity.%s" $resource) (index $runs.requests $name | toString) -}}
{{- if $agent -}}
{{- $unitPod := include "spire.runQuota.agentPodRequest" (dict "pod" $sizes.unitPod "resource" $resource "agent" $agent) | atoi -}}
{{- $signInPod := include "spire.runQuota.agentPodRequest" (dict "pod" $sizes.signInPod "resource" $resource "agent" $agent) | atoi -}}
{{- $unit := add $unitPod (index $sizes.proxyPod.requests $resource) (index $sizes.webPod.requests $resource) -}}
{{- $needs = append $needs (dict "key" (printf "requests.%s" $name) "kind" $resource "need" (add (mul $units $unit) $signInPod)) -}}
{{- end -}}
{{- $unit := add (index $sizes.unitPod.limits $resource) (index $sizes.proxyPod.limits $resource) (index $sizes.webPod.limits $resource) -}}
{{- $needs = append $needs (dict "key" (printf "limits.%s" $name) "kind" $resource "need" (add (mul $units $unit) (index $sizes.signInPod.limits $resource))) -}}
{{- end -}}
{{- $needs = append $needs (dict "key" "persistentvolumeclaims" "kind" "count" "need" (mul 2 $builds)) -}}
{{- $disk := include "spire.quantity.memoryMi" (toString $runs.disk.size) -}}
{{- if $disk -}}
{{- $needs = append $needs (dict "key" "requests.storage" "kind" "memoryMi" "need" (mul $builds (add (atoi $disk) $sizes.checkDiskMi))) -}}
{{- end -}}
{{- $suffixes := dict "count" "" "cpuMillis" "m" "memoryMi" "Mi" -}}
{{- $small := list -}}
{{- range $needs -}}
{{- $value := index $runs.quota .key | toString -}}
{{- $have := include (printf "spire.quantity.%s" .kind) $value -}}
{{- if and $have (lt (atoi $have) (int .need)) -}}
{{- $small = append $small (printf "runWorker.runs.quota.%s is %s and must be at least %d%s" .key $value (int .need) (index $suffixes .kind)) -}}
{{- end -}}
{{- end -}}
{{- if $small -}}
{{- fail (printf "The run namespace's quota is too small for %d review slots (runWorker.reviewConcurrency), %d build slots (runWorker.buildConcurrency) and a seat sign-in: %s. See deploy/README.md, \"Several builds at a time\"." $reviews $builds (join "; " $small)) -}}
{{- end -}}
{{- end -}}
