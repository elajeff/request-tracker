# Email notifications

When support comments on a request, changes its status or reopens it, the person who created it gets an email. Their account needs an [email address](authentication.md#managing-accounts) and has to be enabled, and nobody gets email about their own changes. Priority changes, assignments and edits send nothing.

## How sending works

The change and the email are saved in the same database transaction, in the `email_outbox` table. Each backend checks the table every 10 seconds, so several backends can share the work: a row stays locked while one of them sends it.

A failed email is tried again after 1, 5, 30 and 120 minutes. After the fifth failure it is marked failed and stays in the table. Delivery is at-least-once: a backend that stops after the mail server accepted an email, but before the row was removed, sends it again.

To retry the failed ones, run this on the database:

```sql
UPDATE email_outbox SET failed_at = NULL, attempts = 0, next_attempt_at = now() WHERE failed_at IS NOT NULL;
```

## Settings

Without `spring.mail.host` nothing is queued or sent, so turning email on later doesn't send old notifications. A mail server that is down doesn't affect the health endpoints.

| Environment variable | Value |
| --- | --- |
| `SPRING_MAIL_HOST` | Mail server |
| `SPRING_MAIL_PORT` | Its port |
| `MAIL_FROM` | Sender address, `request-tracker@localhost` if unset |
| `SPRING_MAIL_USERNAME`, `SPRING_MAIL_PASSWORD` | Login, if the server needs one. Also set `SPRING_MAIL_PROPERTIES_MAIL_SMTP_AUTH` and `SPRING_MAIL_PROPERTIES_MAIL_SMTP_STARTTLS_ENABLE` to `true` |

## Locally

Docker Compose runs [Mailpit](https://mailpit.axllent.org/), which catches every email instead of delivering it. Open `http://127.0.0.1:8025` to read them.

## Kubernetes

Set `backend.mail.host`, `port` and `from` in the chart values. For a server that needs a login, put `username` and `password` in a Secret and name it in `backend.mail.existingSecret`; the chart then requires STARTTLS.
