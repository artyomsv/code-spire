{{/*
Refuses a runWorker.runs.egress.store that is neither of its two shapes, or whose block holds a whole private range. The
run worker refuses the same at its start; here it is one line at install time. Renders nothing.
*/}}
{{- define "spire.runStoreEgress.check" -}}
{{- $keys := keys . | sortAlpha | join "," -}}
{{- if not (has $keys (list "cidr,port" "namespace,podLabels,port")) -}}
{{- fail (printf "runWorker.runs.egress.store has the keys %s; give cidr and port, or namespace, podLabels and port." $keys) -}}
{{- end -}}
{{- if or (lt (int .port) 1) (gt (int .port) 65535) -}}
{{- fail (printf "runWorker.runs.egress.store.port is %v; give a port from 1 to 65535." .port) -}}
{{- end -}}
{{- if hasKey . "cidr" -}}
{{- include "spire.runStoreEgress.checkBlock" (toString .cidr) -}}
{{- else if or (not .namespace) (not .podLabels) -}}
{{- fail "runWorker.runs.egress.store needs a namespace and at least one of its podLabels: a namespace alone would open every pod in it." -}}
{{- end -}}
{{- end -}}

{{/*
A private range is given as its first two octets in one number, and its prefix. A block holds it when the block's prefix
is no longer and both numbers agree in the bits of that prefix. Every range here has a prefix of 16 or less.
*/}}
{{- define "spire.runStoreEgress.checkBlock" -}}
{{- if not (regexMatch "^([0-9]{1,3}\\.){3}[0-9]{1,3}/([0-9]|[12][0-9]|3[0-2])$" .) -}}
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
{{- end -}}
