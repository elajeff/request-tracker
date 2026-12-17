ALTER TABLE login_accounts ADD COLUMN email VARCHAR(254);

-- Emails waiting to be sent. A sent email's row is deleted; one that is given up on keeps failed_at.
CREATE TABLE email_outbox (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    -- Cascades because backends and demo resets from before this table delete requests during a rollout.
    request_id UUID NOT NULL REFERENCES service_requests(id) ON DELETE CASCADE,
    recipient VARCHAR(254) NOT NULL,
    subject TEXT NOT NULL,
    body TEXT NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    failed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
