-- Status of each draft preparation stage (editor, photo, caption, vision QA), shown on the review pages.
-- Run once against the application database, before deploying the code that reads these columns.
-- Existing posts keep NULL statuses and show as "not tracked".
ALTER TABLE posts
    ADD COLUMN editor_status  VARCHAR(16)  NULL,
    ADD COLUMN editor_note    TEXT         NULL,
    ADD COLUMN photo_status   VARCHAR(16)  NULL,
    ADD COLUMN photo_note     TEXT         NULL,
    ADD COLUMN caption_status VARCHAR(16)  NULL,
    ADD COLUMN caption_note   TEXT         NULL,
    ADD COLUMN qa_status      VARCHAR(16)  NULL,
    ADD COLUMN qa_note        TEXT         NULL;
