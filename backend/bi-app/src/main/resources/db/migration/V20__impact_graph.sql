CREATE TABLE bi_graph_build (
 tenant VARCHAR(128) PRIMARY KEY,
 active_ns VARCHAR(64),
 previous_ns VARCHAR(64),
 digest VARCHAR(64),
 model_version BIGINT,
 edges INTEGER NOT NULL DEFAULT 0,
 unresolved INTEGER NOT NULL DEFAULT 0,
 checked_at BIGINT NOT NULL DEFAULT 0,
 lease_until BIGINT NOT NULL DEFAULT 0,
 worker VARCHAR(64),
 failures INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE bi_graph_batch (
 ns VARCHAR(64) PRIMARY KEY,
 tenant VARCHAR(128) NOT NULL,
 created_at BIGINT NOT NULL
);
CREATE INDEX bi_graph_age ON bi_graph_batch(tenant,created_at);
