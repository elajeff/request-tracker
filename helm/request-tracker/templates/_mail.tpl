{{- define "request-tracker.mailEnv" -}}
{{- with .Values.backend.mail }}
{{- if .host }}
- name: SPRING_MAIL_HOST
  value: {{ .host | quote }}
- name: SPRING_MAIL_PORT
  value: {{ .port | quote }}
- name: MAIL_FROM
  value: {{ .from | quote }}
{{- if .existingSecret }}
- name: SPRING_MAIL_USERNAME
  valueFrom: {secretKeyRef: {name: {{ .existingSecret }}, key: username}}
- name: SPRING_MAIL_PASSWORD
  valueFrom: {secretKeyRef: {name: {{ .existingSecret }}, key: password}}
- name: SPRING_MAIL_PROPERTIES_MAIL_SMTP_AUTH
  value: "true"
# Refuses to send the password if the server offers no TLS.
- name: SPRING_MAIL_PROPERTIES_MAIL_SMTP_STARTTLS_ENABLE
  value: "true"
- name: SPRING_MAIL_PROPERTIES_MAIL_SMTP_STARTTLS_REQUIRED
  value: "true"
{{- end }}
{{- end }}
{{- end }}
{{- end }}
