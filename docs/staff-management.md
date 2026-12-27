# Staff and request history

## Staff

Support users manage a staff list: people that requests can be assigned to. Staff are not login accounts.

- Create, rename, deactivate and reactivate staff from the dashboard. There is no delete.
- Names are 1-120 characters. Duplicates are allowed; the API tells them apart by ID, and the dashboard adds the first 8 characters of the ID to the label only when two people share a name.
- Deactivating someone keeps their existing assignments but blocks new ones. Reassigning or unassigning still works. Their requests show them as inactive.
- The staff search is a case-insensitive substring match on the name. `%`, `_` and `\` are matched literally.

API:

| Call | Body |
| --- | --- |
| `POST /api/staff` | `{"name": "Alex"}` |
| `PUT /api/staff/{id}` | `{"name": "Alex"}` |
| `PATCH /api/staff/{id}/active` | `{"active": false}` |
| `GET /api/staff?q=&limit=&cursor=` | |
| `PATCH /api/requests/{id}/assignment` | `{"staffId": "<uuid>"}` or `{"unassign": true}` |

An assignment can include who the request was assigned to before, as `"original": {"staffId": "<uuid>"}` with `null` for nobody. If someone else has changed it since, the answer is 409 and nothing is saved. `PATCH /api/requests/{id}/priority` does the same with `"original": {"priority": "LOW"}`. The dashboard sends both.

Filter the request queue with `staffId=<uuid>` or `unassigned=true`, not both. `urgent=true` lists only urgent requests, on its own or with either of them.

## History

Every change to a request (created, title, description, status, priority, assignee, and marked urgent) adds a history entry in the same transaction as the change. The entry stores the old and new value and, since V6, who made the change. Entries from before V6 have no actor. Renaming a staff member does not rewrite old entries. This is a convenience log, not a tamper-proof audit trail.

Renaming, deactivating or reactivating someone also adds an entry to each unresolved request assigned to them. Assignees are stored as `name [ID]`; the dashboard shows the name, with a short code when a change is between two people who share it.

A new request that support hasn't answered goes up one priority step each time its respond-by time passes, and an overdue HIGH one is marked urgent. The history shows both as made by `system`. Reopening a resolved request makes it new again with a full respond-by time, and a reason is saved as a comment. Urgent is cleared by a support comment, a status change or a priority change, without an entry of its own.

Open a request and then **Change history** to read it, newest first.

## Pagination

Requests, comments, history, staff and accounts use cursors. Urgent requests come first, then the rest, each newest first. Comments and history are newest first too. Staff are ordered by name, then ID, and accounts by username. Pass `nextCursor` from one page as `cursor` in the next call. When you change a filter or search text, start again without a cursor.

## Migrations

V5 replaced the free-text assignee with the staff table. Every old assignee became its own inactive staff record, linked to its request, so nothing was merged by guesswork. A blank legacy name has to be renamed before it can be reactivated.
