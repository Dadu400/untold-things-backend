-- Manual New Year Edition choice, set by the moderator: true = always, false = never,
-- NULL = decide from the letter's text (the frontend's automatic detection).
-- Nullable and additive, so older app versions keep working against this schema (rollback-safe).
ALTER TABLE untold_message ADD COLUMN new_year_edition BOOLEAN;
