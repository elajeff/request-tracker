-- A single row with the time of the last demo data reset. '-infinity' means never.
CREATE TABLE demo_reset (
    last_reset_at TIMESTAMPTZ NOT NULL
);
INSERT INTO demo_reset (last_reset_at) VALUES ('-infinity');
