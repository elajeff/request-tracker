-- Searching inside the random ID made numbers match requests that don't contain them.
CREATE INDEX service_requests_text_idx
    ON service_requests USING gin (lower(title || ' ' || description) gin_trgm_ops);
DROP INDEX service_requests_search_idx;
-- Statistics on the indexed expression, or Postgres guesses that rare words are common.
ANALYZE service_requests;
