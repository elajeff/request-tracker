ALTER TABLE service_requests ADD COLUMN urgent BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE request_history DROP CONSTRAINT request_history_field_check;
ALTER TABLE request_history ADD CONSTRAINT request_history_field_check
    CHECK (field IN ('CREATED', 'TITLE', 'DESCRIPTION', 'STATUS', 'PRIORITY', 'ASSIGNEE', 'OWNER', 'URGENT'));

-- Triggers, so changes made through backends from before this migration count during a rollout.
CREATE FUNCTION clear_urgent() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    NEW.urgent := FALSE;
    RETURN NEW;
END $$;

CREATE TRIGGER service_requests_clear_urgent BEFORE UPDATE ON service_requests FOR EACH ROW
    WHEN (NEW.status <> 'NEW' OR NEW.first_response_at IS NOT NULL OR NEW.priority <> OLD.priority)
    EXECUTE FUNCTION clear_urgent();

-- A comment by a support account is a first response. Backends from before V10 don't record it themselves.
CREATE FUNCTION record_support_comment() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    UPDATE service_requests SET first_response_at = NEW.created_at
        WHERE id = NEW.request_id AND first_response_at IS NULL
        AND EXISTS (SELECT 1 FROM login_accounts WHERE id = NEW.author_account_id AND role = 'SUPPORT');
    RETURN NULL;
END $$;

CREATE TRIGGER request_comments_first_response AFTER INSERT ON request_comments
    FOR EACH ROW EXECUTE FUNCTION record_support_comment();
