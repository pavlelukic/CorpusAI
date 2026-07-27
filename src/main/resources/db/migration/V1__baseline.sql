CREATE EXTENSION IF NOT EXISTS vector;

-- The `embeddings` table itself is not defined here. PgVectorEmbeddingStore creates it on
-- startup (see VectorStoreConfig), which happens after Flyway, so the library owns its
-- shape and dimension. Only the extension has to be in place beforehand.