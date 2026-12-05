-- Searching pending drafts again for photos posted after the draft was made (PhotoRescanService).
-- Run once against the application database, before deploying the code that reads these columns.
ALTER TABLE posts
    ADD COLUMN photo_rescan_count   INT      NULL,
    ADD COLUMN photo_last_rescan_at DATETIME NULL,
    ADD COLUMN photo_upgraded_at    DATETIME NULL,
    ADD COLUMN photo_rescan_seen    TEXT     NULL;
