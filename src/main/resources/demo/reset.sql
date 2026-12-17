-- Puts the public demo database back to a small set of sample requests. DemoReset runs it in one
-- transaction, after saving the demo accounts and putting DEMO_OWNER (may be empty) in demo.owner_name.
-- Keeps demo-requester, demo-support, the DEMO_OWNER account and their sessions.

-- Writes in progress finish first, so the history they add is deleted too.
LOCK TABLE service_requests IN EXCLUSIVE MODE;

DELETE FROM request_comments;
DELETE FROM request_history;
DELETE FROM service_requests;
DELETE FROM support_staff;
-- Signed-out sessions (no principal) stay: they hold the CSRF token the sign-in form posts.
DELETE FROM spring_session WHERE principal_name NOT IN ('demo-requester', 'demo-support', current_setting('demo.owner_name'));
DELETE FROM login_accounts WHERE username NOT IN ('demo-requester', 'demo-support', current_setting('demo.owner_name'));

-- Hashes of random strings nobody kept, so signing in as these accounts always fails.
INSERT INTO login_accounts (id, username, password_hash, role) VALUES
    (gen_random_uuid(), 'maria.santos', '{bcrypt}$2a$10$dBKcbywnvccT.6Czbk8cYu6CPfVK5qvpQ6b3SAptNKVnuV2U8R9v.', 'REQUESTER'),
    (gen_random_uuid(), 'tom.becker', '{bcrypt}$2a$10$g.M9cBk0../kWg3GRa1CnuEb0jZwEvorGkrqRAPkc3e8dzrYc.0mm', 'REQUESTER');

INSERT INTO support_staff (id, name) VALUES
    (gen_random_uuid(), 'Alex Chen'),
    (gen_random_uuid(), 'Priya Raman'),
    (gen_random_uuid(), 'Sam Ortiz');

-- Numbered so the history and comments below can refer to each request.
CREATE TEMP TABLE sample_requests (
    n INT PRIMARY KEY,
    id UUID NOT NULL DEFAULT gen_random_uuid(),
    title TEXT NOT NULL,
    description TEXT NOT NULL,
    status TEXT NOT NULL,
    priority TEXT NOT NULL,
    owner TEXT NOT NULL,
    assignee TEXT,
    created_at TIMESTAMPTZ NOT NULL
) ON COMMIT DROP;

INSERT INTO sample_requests (n, title, description, status, priority, owner, assignee, created_at) VALUES
    (1, 'Laptop battery drains in under an hour',
        'My laptop goes from full to empty in about 50 minutes with only email and Teams open. It started after last week''s update.',
        'RESOLVED', 'MEDIUM', 'demo-requester', 'Sam Ortiz', now() - interval '13 days'),
    (2, 'New starter needs accounts by Monday',
        'Jana Novak joins Finance on Monday. She needs a laptop, email, VPN and access to the Finance shared drive.',
        'RESOLVED', 'HIGH', 'maria.santos', 'Priya Raman', now() - interval '12 days'),
    (3, 'Meeting room B screen shows no signal',
        'The screen in meeting room B says No signal when I plug in the HDMI cable. Tried two different laptops.',
        'RESOLVED', 'LOW', 'demo-requester', 'Alex Chen', now() - interval '11 days'),
    (4, 'Printer on 2nd floor jams on double-sided jobs',
        'The printer by the kitchen jams every time I print double-sided. Single-sided works fine.',
        'IN_PROGRESS', 'LOW', 'demo-requester', 'Alex Chen', now() - interval '9 days'),
    (5, 'Can''t connect to VPN from home',
        'The VPN client says authentication failed since I changed my password yesterday. Web email still works.',
        'IN_PROGRESS', 'HIGH', 'demo-requester', 'Priya Raman', now() - interval '6 days'),
    (6, 'Second monitor for my desk',
        'Could I get a second monitor? I work with large spreadsheets most of the day. Desk 3.14.',
        'NEW', 'MEDIUM', 'demo-requester', NULL, now() - interval '4 days'),
    (7, 'Outlook keeps asking for my password',
        'Outlook asks for my password every few minutes. Typing it in works, but the prompt comes back.',
        'IN_PROGRESS', 'MEDIUM', 'tom.becker', 'Sam Ortiz', now() - interval '3 days'),
    (8, 'Office too cold in the mornings',
        'The open-plan area on the 3rd floor is about 17 degrees until 11. Can the heating start earlier?',
        'NEW', 'HIGH', 'demo-requester', NULL, now() - interval '2 days'),
    (9, 'Office chair keeps sinking',
        'The gas lift on my chair is broken. It sinks to the lowest setting within a few minutes. Desk 3.14.',
        'NEW', 'MEDIUM', 'demo-requester', NULL, now() - interval '20 hours'),
    (10, 'Projects folder missing from shared drive',
        'The Projects 2026 folder disappeared from the shared drive this morning. Several of us need it for a deadline today.',
        'NEW', 'HIGH', 'demo-requester', 'Alex Chen', now() - interval '5 hours');

INSERT INTO service_requests (id, title, description, status, priority, created_at, owner_id, assignee_id)
SELECT r.id, r.title, r.description, r.status, r.priority, r.created_at, a.id, s.id
FROM sample_requests r
    LEFT JOIN login_accounts a ON a.username = r.owner
    LEFT JOIN support_staff s ON s.name = r.assignee;

-- Same rows the app writes: CREATED holds the title, ASSIGNEE holds "name [staff id]",
-- and requests start at MEDIUM because only support sets priority.
INSERT INTO request_history (request_id, field, old_value, new_value, actor_account_id, actor_username, changed_at)
SELECT r.id, h.field, h.old_value, coalesce(s.name || ' [' || s.id || ']', h.new_value, r.title),
    a.id, h.actor, r.created_at + h.after::interval
FROM (VALUES
    (1, 'CREATED', NULL, NULL, 'demo-requester', '0'),
    (1, 'ASSIGNEE', NULL, 'Sam Ortiz', 'demo-support', '40 minutes'),
    (1, 'STATUS', 'NEW', 'IN_PROGRESS', 'demo-support', '1 hour'),
    (1, 'STATUS', 'IN_PROGRESS', 'RESOLVED', 'demo-support', '2 days'),
    (2, 'CREATED', NULL, NULL, 'maria.santos', '0'),
    (2, 'PRIORITY', 'MEDIUM', 'HIGH', 'demo-support', '15 minutes'),
    (2, 'ASSIGNEE', NULL, 'Priya Raman', 'demo-support', '16 minutes'),
    (2, 'STATUS', 'NEW', 'IN_PROGRESS', 'demo-support', '1 hour'),
    (2, 'STATUS', 'IN_PROGRESS', 'RESOLVED', 'demo-support', '3 days'),
    (3, 'CREATED', NULL, NULL, 'demo-requester', '0'),
    (3, 'PRIORITY', 'MEDIUM', 'LOW', 'demo-support', '1 hour'),
    (3, 'ASSIGNEE', NULL, 'Alex Chen', 'demo-support', '1 day'),
    (3, 'STATUS', 'NEW', 'IN_PROGRESS', 'demo-support', '1 day 5 minutes'),
    (3, 'STATUS', 'IN_PROGRESS', 'RESOLVED', 'demo-support', '1 day 3 hours'),
    (4, 'CREATED', NULL, NULL, 'demo-requester', '0'),
    (4, 'PRIORITY', 'MEDIUM', 'LOW', 'demo-support', '2 hours'),
    (4, 'ASSIGNEE', NULL, 'Alex Chen', 'demo-support', '2 hours 1 minute'),
    (4, 'STATUS', 'NEW', 'IN_PROGRESS', 'demo-support', '1 day'),
    (5, 'CREATED', NULL, NULL, 'demo-requester', '0'),
    (5, 'PRIORITY', 'MEDIUM', 'HIGH', 'demo-support', '10 minutes'),
    (5, 'ASSIGNEE', NULL, 'Priya Raman', 'demo-support', '11 minutes'),
    (5, 'STATUS', 'NEW', 'IN_PROGRESS', 'demo-support', '30 minutes'),
    (6, 'CREATED', NULL, NULL, 'demo-requester', '0'),
    (6, 'PRIORITY', 'MEDIUM', 'LOW', 'demo-support', '3 hours'),
    (6, 'PRIORITY', 'LOW', 'MEDIUM', 'system', '3 days 3 hours'),
    (7, 'CREATED', NULL, NULL, 'tom.becker', '0'),
    (7, 'ASSIGNEE', NULL, 'Sam Ortiz', 'demo-support', '1 hour'),
    (7, 'STATUS', 'NEW', 'IN_PROGRESS', 'demo-support', '1 hour 2 minutes'),
    (8, 'CREATED', NULL, NULL, 'demo-requester', '0'),
    (8, 'PRIORITY', 'MEDIUM', 'HIGH', 'system', '1 day'),
    (8, 'URGENT', 'No', 'Yes', 'system', '1 day 6 hours'),
    (9, 'CREATED', NULL, NULL, 'demo-requester', '0'),
    (10, 'CREATED', NULL, NULL, 'demo-requester', '0'),
    (10, 'PRIORITY', 'MEDIUM', 'HIGH', 'demo-support', '20 minutes'),
    (10, 'ASSIGNEE', NULL, 'Alex Chen', 'demo-support', '21 minutes')
) AS h (n, field, old_value, new_value, actor, after)
    JOIN sample_requests r ON r.n = h.n
    LEFT JOIN support_staff s ON h.field = 'ASSIGNEE' AND s.name = h.new_value
    LEFT JOIN login_accounts a ON a.username = h.actor
-- Ids follow insert order, and the history panel lists entries by id.
ORDER BY r.created_at + h.after::interval;

INSERT INTO request_comments (request_id, author_account_id, author_username, body, created_at)
SELECT r.id, a.id, a.username, c.body, r.created_at + c.after::interval
FROM (VALUES
    (1, 'demo-support', 'Battery health shows 61% of its original capacity. I''ve ordered a replacement.', '1 hour 5 minutes'),
    (1, 'demo-requester', 'New battery lasts the whole day now. Thanks!', '2 days 1 hour'),
    (2, 'maria.santos', 'Her manager is Lena Fischer if you need anything approved.', '30 minutes'),
    (2, 'demo-support', 'Laptop and accounts are ready. Lena has the sign-in details.', '3 days'),
    (5, 'demo-support', 'Your VPN profile still has the old password saved. Can you remove the profile and add it again?', '40 minutes'),
    (5, 'demo-requester', 'Removed and added it again, same error.', '1 day'),
    (7, 'demo-support', 'Which Outlook version are you on? It''s under File, Office Account.', '1 hour 10 minutes')
) AS c (n, author, body, after)
    JOIN sample_requests r ON r.n = c.n
    JOIN login_accounts a ON a.username = c.author
ORDER BY r.created_at + c.after::interval;

-- The app sets this when support first moves a request out of NEW or comments on it.
UPDATE service_requests r SET first_response_at = LEAST(
    (SELECT min(h.changed_at) FROM request_history h
        WHERE h.request_id = r.id AND h.field = 'STATUS' AND h.old_value = 'NEW'),
    (SELECT min(c.created_at) FROM request_comments c JOIN login_accounts a ON a.id = c.author_account_id
        WHERE c.request_id = r.id AND a.role = 'SUPPORT'));

-- The inserts started every respond-by window now. Move each back to the last priority change, or to creation.
UPDATE service_requests r SET
    respond_by = r.respond_by - (now() - coalesce((SELECT max(h.changed_at) FROM request_history h
        WHERE h.request_id = r.id AND h.field = 'PRIORITY'), r.created_at)),
    urgent = EXISTS (SELECT 1 FROM request_history h WHERE h.request_id = r.id AND h.field = 'URGENT');
