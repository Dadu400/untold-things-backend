-- Private author links: SHA-256 (hex) of a random per-message token that only the author receives.
-- Nullable and additive, so older app versions keep working against this schema (rollback-safe),
-- and messages copied from SQL Server (no token) simply have no author link.
ALTER TABLE untold_message
    ADD COLUMN author_token_hash VARCHAR(64)
        CONSTRAINT untold_message_author_token_hash_format CHECK (author_token_hash ~ '^[0-9a-f]{64}$');
