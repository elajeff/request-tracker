-- For the urgent requests at the top of the queue. The rest still use the queue indexes from V4 to V6.
CREATE INDEX service_requests_urgent_queue_idx ON service_requests (created_at DESC, id DESC) WHERE urgent;
