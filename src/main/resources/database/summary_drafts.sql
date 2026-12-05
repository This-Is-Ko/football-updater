-- Links a player post to the summary draft built from it (automatic summary drafts). NULL when not in a summary.
-- Run once against the application database, before deploying the code that reads this column.
ALTER TABLE posts
    ADD COLUMN summary_post_id INT NULL,
    ADD INDEX idx_posts_summary_post_id (summary_post_id);
