# ADR 0002: Run escalation and email from the backend and PostgreSQL

- **Status:** Accepted
- **Date:** 2026-12-17

## Context

Unanswered requests have to be raised even when nobody has the dashboard open, and requesters should hear when support answers. The backend can run with several replicas, and a rolling update runs the old and new versions together. A mail server can be slow or down.

## Decision

- A scheduled job in every backend looks for overdue requests once a minute and locks them with `FOR UPDATE SKIP LOCKED`. There is no leader election, separate worker or message broker.
- Urgent is a stored column, so the queue can sort and filter by it.
- A change and its email are saved in one transaction in an `email_outbox` table. A second scheduled task sends from it, one locked row per transaction, and retries failures.
- Triggers set the respond-by time and clear urgent, so writes from older backends and the demo reset follow the same rules.

## Consequences

- PostgreSQL is the only thing to run besides the app and the mail server.
- Delivery is at-least-once. A backend that stops after the mail server accepted an email, but before the row was removed, sends it again.
- A database transaction stays open while an email is being sent, and each backend sends one at a time, at most 20 per run with 10 seconds between runs.
- The recipient and text are stored when the change is made. Changing or removing the address later doesn't affect queued emails.
- Escalation is up to about a minute late, and nothing is raised while no backend is running.
- Respond-by times count calendar hours, with no working hours or holidays.
- The overdue query has no index of its own. One run raises at most 100 requests in a single transaction, longest overdue first, so a larger backlog takes several minutes to clear.
- Emails that are given up stay in the table until [retried by hand](../email.md#how-sending-works).
