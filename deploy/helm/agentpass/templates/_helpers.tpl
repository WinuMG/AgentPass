{{- define "agentpass.fullname" -}}
{{- printf "%s-%s" .Release.Name .Chart.Name | trunc 63 | trimSuffix "-" -}}
{{- end -}}

{{- define "agentpass.labels" -}}
app.kubernetes.io/name: {{ .Chart.Name }}
app.kubernetes.io/instance: {{ .Release.Name }}
app.kubernetes.io/version: {{ .Chart.AppVersion | quote }}
{{- end -}}

{{- define "agentpass.selectorLabels" -}}
app.kubernetes.io/name: {{ .Chart.Name }}
app.kubernetes.io/instance: {{ .Release.Name }}
{{- end -}}

{{/* The issuer, refused at install time unless it is an https URL without a trailing slash (AgentPass would refuse it
     at startup anyway, with every pod in a crash loop). */}}
{{- define "agentpass.issuer" -}}
{{- $issuer := required "config.issuer is required (the public https address of AgentPass)" .Values.config.issuer -}}
{{- if not (hasPrefix "https://" $issuer) -}}
{{- fail (printf "config.issuer must start with https:// (got %q); AgentPass refuses plain http outside localhost" $issuer) -}}
{{- end -}}
{{- if hasSuffix "/" $issuer -}}
{{- fail (printf "config.issuer must not end with '/' (got %q)" $issuer) -}}
{{- end -}}
{{- $issuer -}}
{{- end -}}

{{/* Passkey relying party id: config.webauthn.rpId, else the issuer's host name (no port). */}}
{{- define "agentpass.webauthnRpId" -}}
{{- if .Values.config.webauthn.rpId -}}
{{- .Values.config.webauthn.rpId -}}
{{- else -}}
{{- (urlParse (include "agentpass.issuer" .)).hostname -}}
{{- end -}}
{{- end -}}

{{/* Passkey origins: config.webauthn.origins, else the issuer (the pages are served there). */}}
{{- define "agentpass.webauthnOrigins" -}}
{{- default (include "agentpass.issuer" .) .Values.config.webauthn.origins -}}
{{- end -}}
