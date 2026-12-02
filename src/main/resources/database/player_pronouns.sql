-- Optional per-player pronouns for generated captions. Null uses IG_POST_DEFAULT_PRONOUNS (default she/her).
ALTER TABLE players
    ADD COLUMN pronouns VARCHAR(32) NULL;
