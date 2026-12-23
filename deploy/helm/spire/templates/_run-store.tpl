{{/*
Refuses a runWorker.runs.egress.store that the run worker would refuse at its start: neither of its two shapes, a port, a
block, a namespace or a label that is not a valid one, or a block that a run may not reach. Here it is one line at install
time. The run worker's rules are in KubernetesStoreSettings, AllowedCidrs and LabelSyntax: change both sides together.
Renders nothing.
*/}}
{{- define "spire.runStoreEgress.check" -}}
{{- $keys := keys . | sortAlpha | join "," -}}
{{- if not (has $keys (list "cidr,port" "namespace,podLabels,port")) -}}
{{- fail (printf "runWorker.runs.egress.store has the keys %s; give cidr and port, or namespace, podLabels and port." $keys) -}}
{{- end -}}
{{- /* The text is checked before it is converted: int reads true as 1. */ -}}
{{- if or (not (regexMatch "^[1-9][0-9]{0,4}$" (toString .port))) (gt (int .port) 65535) -}}
{{- fail (printf "runWorker.runs.egress.store.port is %v; give a whole number from 1 to 65535." .port) -}}
{{- end -}}
{{- if hasKey . "cidr" -}}
{{- include "spire.runStoreEgress.checkBlock" (toString .cidr) -}}
{{- else if or (not .namespace) (not .podLabels) (not (kindIs "map" .podLabels)) -}}
{{- fail "runWorker.runs.egress.store needs a namespace and at least one of its podLabels, as key: value. A namespace alone would open every pod in it." -}}
{{- else -}}
{{- include "spire.runStoreEgress.checkPods" . -}}
{{- end -}}
{{- end -}}

{{/*
The namespace and the labels go into every proxy pod's network policy. The API server refuses that policy for one bad name,
and then no run starts, with or without a store. An empty label value is valid in Kubernetes, and the run worker has no way
to read one from key=value.
*/}}
{{- define "spire.runStoreEgress.checkPods" -}}
{{- if not (regexMatch "^[a-z0-9]([-a-z0-9]{0,61}[a-z0-9])?$" (toString .namespace)) -}}
{{- fail (printf "runWorker.runs.egress.store.namespace is %q; give the name of a Kubernetes namespace." (toString .namespace)) -}}
{{- end -}}
{{- range $key, $value := .podLabels -}}
{{- if or (not (regexMatch "^([a-z0-9]([-a-z0-9]*[a-z0-9])?(\\.[a-z0-9]([-a-z0-9]*[a-z0-9])?)*/)?[A-Za-z0-9]([-A-Za-z0-9_.]{0,61}[A-Za-z0-9])?$" $key)) (gt (len (index (splitList "/" $key) 0)) 253) -}}
{{- fail (printf "runWorker.runs.egress.store.podLabels has the key %q; give a valid Kubernetes label key." $key) -}}
{{- end -}}
{{- if not (regexMatch "^[A-Za-z0-9]([-A-Za-z0-9_.]{0,61}[A-Za-z0-9])?$" (toString $value)) -}}
{{- fail (printf "runWorker.runs.egress.store.podLabels has the value %q for the key %q; give a valid Kubernetes label value that is not empty." (toString $value) $key) -}}
{{- end -}}
{{- end -}}
{{- end -}}

{{/*
A private range is given as its first two octets in one number, and its prefix. A block holds it when the block's prefix
is no longer and both numbers agree in the bits of that prefix. Every range here has a prefix of 16 or less. An octet with
a leading zero is refused, because some readers take it as octal. After the loop every block that starts with 127 or
169.254 is inside loopback or link-local: a wider one holds the whole range and has failed already.
*/}}
{{- define "spire.runStoreEgress.checkBlock" -}}
{{- if not (regexMatch "^((25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])\\.){3}(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])/([0-9]|[12][0-9]|3[0-2])$" .) -}}
{{- fail (printf "runWorker.runs.egress.store.cidr is %q; give one IPv4 block as address/prefix, such as 192.0.2.10/32." .) -}}
{{- end -}}
{{- $prefix := regexFind "[0-9]+$" . | int -}}
{{- $octets := splitList "." . -}}
{{- $block := add (mul (index $octets 0 | int) 256) (index $octets 1 | int) -}}
{{- range list (list "10.0.0.0/8" 2560 8) (list "172.16.0.0/12" 44048 12) (list "192.168.0.0/16" 49320 16) (list "169.254.0.0/16" 43518 16) (list "100.64.0.0/10" 25664 10) (list "127.0.0.0/8" 32512 8) -}}
{{- if le $prefix (index . 2) -}}
{{- $size := 1 -}}
{{- range until (sub 16 $prefix | int) -}}
{{- $size = mul $size 2 -}}
{{- end -}}
{{- if eq (div $block $size) (div (index . 1) $size) -}}
{{- fail (printf "runWorker.runs.egress.store.cidr is %s, which holds the whole private range %s. Name the store's own address." $ (index . 0)) -}}
{{- end -}}
{{- end -}}
{{- end -}}
{{- if or (eq (index $octets 0) "127") (eq $block 43518) -}}
{{- fail (printf "runWorker.runs.egress.store.cidr is %s, which is inside loopback or link-local. A run may never reach those addresses." .) -}}
{{- end -}}
{{- end -}}
