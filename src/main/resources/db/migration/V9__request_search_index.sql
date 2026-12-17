-- Trigram index for the queue search. ServiceRequestRepository has to filter on the same expression to use it.
CREATE EXTENSION IF NOT EXISTS pg_trgm;
CREATE INDEX service_requests_search_idx
    ON service_requests USING gin (lower(title || ' ' || description || ' ' || id::text) gin_trgm_ops);
-- Statistics for the indexed expression; without them common terms get a slower plan.
ANALYZE service_requests;
