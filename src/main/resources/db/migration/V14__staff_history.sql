ALTER TABLE request_history DROP CONSTRAINT request_history_field_check;
ALTER TABLE request_history ADD CONSTRAINT request_history_field_check
    CHECK (field IN ('CREATED', 'TITLE', 'DESCRIPTION', 'STATUS', 'PRIORITY', 'ASSIGNEE', 'OWNER', 'URGENT', 'STAFF'));
