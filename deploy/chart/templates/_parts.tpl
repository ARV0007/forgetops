{{/* The same strict rules for every program: not root, no extra rights, its own files read-only. */}}
{{- define "strict" -}}
allowPrivilegeEscalation: false
readOnlyRootFilesystem: true
capabilities: { drop: [ALL] }
{{- end }}
{{- define "user" -}}
runAsNonRoot: true
runAsUser: {{ . }}
runAsGroup: {{ . }}
fsGroup: {{ . }}
seccompProfile: { type: RuntimeDefault }
{{- end }}
{{/* A disk that survives everything: Argo CD never deletes it, not even when it disappears from Git. */}}
{{- define "disk" -}}
apiVersion: v1
kind: PersistentVolumeClaim
metadata:
  name: {{ .name }}
  namespace: {{ .namespace }}
  annotations: { argocd.argoproj.io/sync-options: "Prune=false,Delete=false" }
spec:
  accessModes: [ReadWriteOnce]
  resources: { requests: { storage: {{ .size }} } }
{{- end }}
{{- define "service" -}}
apiVersion: v1
kind: Service
metadata: { name: {{ .name }}, namespace: {{ .namespace }} }
spec:
  selector: { app: {{ .name }} }
  ports: [{ port: {{ .port }}, targetPort: {{ .port }} }]
{{- end }}
