{{- /*
How many runs of one lane the run worker does at once: a whole number of at least 1, in plain decimal form. Called with a
dict of worker (.Values.runWorker) and key (the value's name in it). It takes every form the run worker takes, such as 01.
A value that is missing or null means the worker's own default: helm upgrade --reuse-values brings the values of the
older chart, and they have no buildConcurrency. A values file's number arrives as a float, and a large one would print as
1e+06.
*/ -}}
{{- define "spire.runWorker.slots" -}}
{{- $value := index .worker .key -}}
{{- if kindIs "invalid" $value -}}
{{- $value = index (dict "reviewConcurrency" 2 "buildConcurrency" 1) .key -}}
{{- end -}}
{{- $slots := toString $value | trim -}}
{{- if kindIs "float64" $value -}}
{{- if eq (floor $value) $value -}}
{{- $slots = printf "%.0f" $value -}}
{{- end -}}
{{- end -}}
{{- $isNumber := regexMatch "^[+]?0*[1-9][0-9]{0,9}$" $slots -}}
{{- if $isNumber -}}
{{- $isNumber = le (atoi $slots) 2147483647 -}}
{{- end -}}
{{- if not $isNumber -}}
{{- fail (printf "runWorker.%s is %q; it must be a whole number of at least 1." .key $slots) -}}
{{- end -}}
{{- atoi $slots -}}
{{- end -}}

{{- /*
The partitions of the two topics that bring the runs, and so the most run workers that can have work. No value of the chart:
a topic's partitions can never be lowered again.
*/ -}}
{{- define "spire.runWorker.partitions" -}}
12
{{- end -}}

{{- /*
How many run workers there are when no deploy is under way. A value that is missing or null is 1: helm upgrade --reuse-values
brings the values of an older chart. A run worker more than the partitions would read nothing, without a word.
*/ -}}
{{- define "spire.runWorker.replicas" -}}
{{- $asked := .Values.runWorker.replicas -}}
{{- if kindIs "invalid" $asked -}}
{{- $asked = 1 -}}
{{- end -}}
{{- $replicas := toString $asked -}}
{{- $most := include "spire.runWorker.partitions" . | atoi -}}
{{- if or (not (regexMatch "^[1-9][0-9]?$" $replicas)) (gt (atoi $replicas) $most) -}}
{{- fail (printf "runWorker.replicas is %q; it must be a whole number from 1 to %d, because each run worker needs a partition of its own. To run none for a while, scale the run worker's Deployment to 0 with kubectl. Do not set runWorker.enabled to false for that: it can delete the run namespace, with the disks of every kept build." $replicas $most) -}}
{{- end -}}
{{- $replicas -}}
{{- end -}}

{{- /*
Refuses, in runWorker.extraEnv, every name that changes a number of the quota sum below: the slots, the build lane, the
agent's requests and limits, the run disk and the drain. The drain is also the time of the pod's preStop hook. The worker's
thread pools read the smallrye names, and an environment variable wins over the worker's own file: the worker would ask for more than the quota was checked for. The name is compared as the worker reads it, so a spelling with dots is found too. So is one with a profile in front
(_PROD_SMALLRYE_... is %prod.smallrye...), which wins over the plain name; every profile is refused, not only the
chart's prod. The partitions are refused in the same way, because they limit runWorker.replicas. An extraEnvFrom Secret or ConfigMap cannot be read at render time, and a file of settings or a Java option
is not looked into (deploy/README.md names them).
*/ -}}
{{- define "spire.runWorker.quotaGuards" -}}
{{- $owned := dict
    "SPIRE_RUN_REVIEW_CONCURRENCY" "reviewConcurrency"
    "SPIRE_RUN_BUILD_CONCURRENCY" "buildConcurrency"
    "SMALLRYE_MESSAGING_WORKER_REVIEW_RUNS_MAX_CONCURRENCY" "reviewConcurrency"
    "SMALLRYE_MESSAGING_WORKER_BUILD_RUNS_MAX_CONCURRENCY" "buildConcurrency"
    "SPIRE_RUN_BUILD_LANE" "buildLane"
    "SPIRE_RUN_K8S_REQUEST_CPU" "runs.requests.cpu"
    "SPIRE_RUN_K8S_REQUEST_MEMORY" "runs.requests.memory"
    "SPIRE_RUN_AGENT_CPU_MILLIS" "runs.limits.cpu"
    "SPIRE_RUN_AGENT_MEMORY_MIB" "runs.limits.memory"
    "SPIRE_RUN_K8S_DISK_SIZE" "runs.disk.size"
    "SPIRE_RUN_DRAIN_SECONDS" "drainSeconds" -}}
{{- range $i, $e := .Values.runWorker.extraEnv -}}
{{- $name := regexReplaceAll "[^A-Za-z0-9]" (toString $e.name) "_" | upper -}}
{{- $name = regexReplaceAll "^_.*_(SMALLRYE_MESSAGING|SPIRE_RUN)_" $name "${1}_" -}}
{{- if eq $name "SPIRE_RUN_TOPIC_PARTITIONS" -}}
{{- fail (printf "runWorker.extraEnv[%d] sets %s. The chart fixes it at %s, and runWorker.replicas may not be more than that." $i $e.name (include "spire.runWorker.partitions" $)) -}}
{{- end -}}
{{- if hasKey $owned $name -}}
{{- fail (printf "runWorker.extraEnv[%d] sets %s. Set runWorker.%s instead: the chart uses that value too, for the quota or for the pod's own times." $i $e.name (index $owned $name)) -}}
{{- end -}}
{{- end -}}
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
The limit of one agent as the run worker takes it, whole millicores or Mi. Called with a dict of root and name (cpu or
memory). It is always compared with the quota, so a form that spire.quantity.* does not read is refused, not skipped. A
value that is missing is files/unit-sizes.yaml's: helm upgrade --reuse-values brings an older chart's values.
The least values are the run worker's own (AgentLimits).
*/ -}}
{{- define "spire.runWorker.agentLimit" -}}
{{- $resource := index (dict "cpu" "cpuMillis" "memory" "memoryMi") .name -}}
{{- $least := index (dict "cpu" 500 "memory" 1024) .name -}}
{{- $limits := .root.Values.runWorker.runs.limits | default dict -}}
{{- $value := index $limits .name -}}
{{- if kindIs "invalid" $value -}}
{{- $sizes := .root.Files.Get "files/unit-sizes.yaml" | fromYaml -}}
{{- int (index $sizes.unitPod.agentLimits $resource) -}}
{{- else -}}
{{- $read := include (printf "spire.quantity.%s" $resource) (toString $value) -}}
{{- if or (eq $read "") (lt (atoi (default "0" $read)) $least) -}}
{{- fail (printf "runWorker.runs.limits.%s is %q; give at least %s, in the form %s." .name (toString $value) (index (dict "cpu" "500m" "memory" "1024Mi") .name) (index (dict "cpu" "2 or 500m" "memory" "4Gi or 512Mi") .name)) -}}
{{- end -}}
{{- $read -}}
{{- end -}}
{{- end -}}

{{- /*
What a pod with an agent requests of one resource (files/unit-sizes.yaml has the formula). Called with a dict of pod,
resource (cpuMillis or memoryMi), agent, the agent's request as a whole number, and limit, the most it may request.
*/ -}}
{{- define "spire.runQuota.agentPodRequest" -}}
{{- $agent := min (atoi .agent) .limit -}}
{{- max (index .pod.leastRequests .resource) (add $agent (index .pod.besideAgent .resource)) -}}
{{- end -}}

{{- /*
Refuses a run namespace's quota that cannot hold every slot at work, and names each key that is too small with the
smallest value that fits. It renders nothing.

A quota key is compared only in a form that spire.quantity.* reads. requests.cpu and requests.memory also need a readable
runWorker.runs.requests value, and requests.storage a readable disk.size. Without it the key is not compared.

What is counted: one unit for each review slot and each build slot, and one seat sign-in. Every unit counts as a unit pod
with a publisher sidecar, a proxy pod and a web pod. Only a run that writes code may have a web pod, and that run has no
sidecar, so this is a little more than needed.

The units are counted once for each of runWorker.replicas: every run worker has all the slots.

With runWorker.drainSeconds above 0 the units are counted twice, because a deploy lets the old run workers finish beside
the new ones. A new one is ready first, so for a moment both can fill their slots, and a /fix waits for no slot at all.
After a whole deploy every old one may still drain. The four pods of one new worker's self-check are counted then too: they
run while the others are full. A deploy starts one new worker at a time.

Several run workers without a drain: the same. An old one that stops leaves the pods of its runs, which go only when
another worker finds them about ten minutes later. The deploy does not wait for that: it can have replaced every old one
by then, and all the new ones take work.

One run worker without a drain: neither is counted, although the same happens there for a moment. Such a quota was always
accepted, and helm upgrade --reuse-values must go on with it. deploy/README.md, "Several builds at a time", says when to
deploy with it. There is no such quota for more than one.

What is not counted:
- The gate and publisher pod of a run in its slot, and a check's pods. They come after the agent's pod and are no larger.
- The self-check's one claim. When it is refused, the worker logs a warning and starts.
- A deploy that comes before all the old pods of the one before it are gone: its run workers, and the pods of the runs that
  they left.
- The self-checks of several run workers that start together, at the first install or when runWorker.replicas is raised by
  more than one. A worker whose check is refused starts again.
- The publisher pod of an approved delivery (requests 100m and 256Mi, limits 1 CPU and 2Gi). It takes no slot, so it can
  run beside a full house. The default quota has room for one; a quota of exactly the smallest values may not.
- The claims of builds that wait or failed.

A build slot counts two claims, and the second is one of two things. A check has the build's work, of disk.size, and the
copy the checks run on, of checkDiskMi. A build that starts from an earlier one has its own disk and that build's, both of
disk.size. A slot is never both: a check and a build that starts from the same work exclude each other. With the build
lane off there are no build slots.
*/ -}}
{{- define "spire.runQuota.check" -}}
{{- $sizes := .Files.Get "files/unit-sizes.yaml" | fromYaml -}}
{{- $runs := .Values.runWorker.runs -}}
{{- $reviews := include "spire.runWorker.slots" (dict "worker" .Values.runWorker "key" "reviewConcurrency") | atoi -}}
{{- $builds := include "spire.runWorker.slots" (dict "worker" .Values.runWorker "key" "buildConcurrency") | atoi -}}
{{- if ne (toString .Values.runWorker.buildLane) "on" -}}
{{- $builds = 0 -}}
{{- end -}}
{{- $drains := gt (include "spire.runWorker.drainSeconds" . | atoi) 0 -}}
{{- $replicas := include "spire.runWorker.replicas" . | atoi -}}
{{- $isTwice := or $drains (gt $replicas 1) -}}
{{- $workers := $replicas -}}
{{- if $isTwice -}}
{{- $workers = mul 2 $replicas -}}
{{- end -}}
{{- $none := dict "pods" 0 "requests" (dict "cpuMillis" 0 "memoryMi" 0) "limits" (dict "cpuMillis" 0 "memoryMi" 0) -}}
{{- $selfCheck := ternary $sizes.selfCheck $none $isTwice -}}
{{- $units := mul $workers (add $reviews $builds) -}}
{{- $buildUnits := mul $workers $builds -}}
{{- $needs := list (dict "key" "pods" "kind" "count" "need" (add (mul 3 $units) 1 $selfCheck.pods)) -}}
{{- range $name, $resource := dict "cpu" "cpuMillis" "memory" "memoryMi" -}}
{{- $agent := include (printf "spire.quantity.%s" $resource) (index $runs.requests $name | toString) -}}
{{- $limit := include "spire.runWorker.agentLimit" (dict "root" $ "name" $name) | atoi -}}
{{- if $agent -}}
{{- $unitPod := include "spire.runQuota.agentPodRequest" (dict "pod" $sizes.unitPod "resource" $resource "agent" $agent "limit" $limit) | atoi -}}
{{- $signInPod := include "spire.runQuota.agentPodRequest" (dict "pod" $sizes.signInPod "resource" $resource "agent" $agent "limit" (index $sizes.signInPod.agentLimits $resource)) | atoi -}}
{{- $unit := add $unitPod (index $sizes.proxyPod.requests $resource) (index $sizes.webPod.requests $resource) -}}
{{- $needs = append $needs (dict "key" (printf "requests.%s" $name) "kind" $resource "need" (add (mul $units $unit) $signInPod (index $selfCheck.requests $resource))) -}}
{{- end -}}
{{- /* A smaller agent does not make the pod's limits smaller here: an init container may be the largest one then. */ -}}
{{- $unitPod := add (index $sizes.unitPod.limits $resource) (max 0 (sub $limit (index $sizes.unitPod.agentLimits $resource))) -}}
{{- $unit := add $unitPod (index $sizes.proxyPod.limits $resource) (index $sizes.webPod.limits $resource) -}}
{{- $needs = append $needs (dict "key" (printf "limits.%s" $name) "kind" $resource "need" (add (mul $units $unit) (index $sizes.signInPod.limits $resource) (index $selfCheck.limits $resource))) -}}
{{- end -}}
{{- $needs = append $needs (dict "key" "persistentvolumeclaims" "kind" "count" "need" (mul 2 $buildUnits)) -}}
{{- $disk := include "spire.quantity.memoryMi" (toString $runs.disk.size) -}}
{{- if $disk -}}
{{- $needs = append $needs (dict "key" "requests.storage" "kind" "memoryMi" "need" (mul $buildUnits (add (atoi $disk) (max (atoi $disk) $sizes.checkDiskMi)))) -}}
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
{{- $each := ternary (printf ", for each of the %d run workers (runWorker.replicas)" $replicas) "" (gt $replicas 1) -}}
{{- $twice := ternary ", with every slot counted twice, because a run worker that a deploy stops leaves its pods for some minutes" "" (gt $replicas 1) -}}
{{- if $drains -}}
{{- $off := ternary "" "; 0 switches that off" (gt $replicas 1) -}}
{{- $twice = printf ", with every slot counted twice, because the old run worker finishes its runs beside the new one (runWorker.drainSeconds%s)" $off -}}
{{- end -}}
{{- fail (printf "The run namespace's quota is too small for %d review slots (runWorker.reviewConcurrency), %d build slots (runWorker.buildConcurrency)%s and a seat sign-in%s: %s. See deploy/README.md, \"Several builds at a time\"." $reviews $builds $each $twice (join "; " $small)) -}}
{{- end -}}
{{- end -}}
