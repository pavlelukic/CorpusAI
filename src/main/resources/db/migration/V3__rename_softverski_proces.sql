UPDATE subjects
SET id = 'softverski-proces'
WHERE id = 'softverski-procesi';

-- Drop any pre-existing ingestion/embedding data tagged under the old name.
-- Neither table is created by a migration: ingestion_log predates Flyway and embeddings is
-- created at runtime by the vector store, so on a fresh database there is nothing to clean.
DO $$
BEGIN
    IF to_regclass('public.ingestion_log') IS NOT NULL THEN
        DELETE FROM ingestion_log WHERE subject_id = 'softverski-procesi';
    END IF;

    IF to_regclass('public.embeddings') IS NOT NULL THEN
        DELETE FROM embeddings WHERE metadata->>'subject_id' = 'softverski-procesi';
    END IF;
END $$;