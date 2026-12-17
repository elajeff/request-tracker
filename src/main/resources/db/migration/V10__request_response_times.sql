-- respond_by is set by a trigger, so it is also filled for backends from before this migration,
-- which keep writing during a rollout, and for demo/reset.sql.
ALTER TABLE service_requests ADD COLUMN respond_by TIMESTAMPTZ;
ALTER TABLE service_requests ADD COLUMN first_response_at TIMESTAMPTZ;

CREATE FUNCTION set_respond_by() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    NEW.respond_by := now() + CASE NEW.priority
        WHEN 'HIGH' THEN interval '6 hours'
        WHEN 'MEDIUM' THEN interval '24 hours'
        ELSE interval '72 hours'
    END;
    RETURN NEW;
END $$;

-- The application writes priority only when it changes, so the window doesn't restart otherwise.
CREATE TRIGGER service_requests_respond_by BEFORE INSERT OR UPDATE OF priority ON service_requests
    FOR EACH ROW EXECUTE FUNCTION set_respond_by();

-- Writing priority fires the trigger, which gives existing requests a window starting now.
-- The first response is the earlier of leaving NEW and the first comment by a support account.
UPDATE service_requests r SET priority = priority, first_response_at = LEAST(
    (SELECT min(h.changed_at) FROM request_history h
        WHERE h.request_id = r.id AND h.field = 'STATUS' AND h.old_value = 'NEW'),
    (SELECT min(c.created_at) FROM request_comments c JOIN login_accounts a ON a.id = c.author_account_id
        WHERE c.request_id = r.id AND a.role = 'SUPPORT'));

ALTER TABLE service_requests ALTER COLUMN respond_by SET NOT NULL;
