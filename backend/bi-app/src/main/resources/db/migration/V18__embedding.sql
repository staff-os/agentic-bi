CREATE TABLE embedding_config (
 tenant VARCHAR(64) PRIMARY KEY,
 revision BIGINT NOT NULL,
 source VARCHAR(16) NOT NULL,
 endpoint VARCHAR(500) NOT NULL,
 model_name VARCHAR(150) NOT NULL,
 key_cipher TEXT NOT NULL,
 timeout_seconds INTEGER NOT NULL,
 dimensions INTEGER NOT NULL
);
