-- Instagram accounts for the INSTAGRAM_FEED photo source, and photo permission/credit on posts.
-- Run once against the application database.
CREATE TABLE photo_source_accounts
(
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    username   VARCHAR(64)  NOT NULL,
    permission VARCHAR(16)  NOT NULL,
    team_id    INT          NULL,
    note       VARCHAR(500) NULL,
    enabled    BIT          NOT NULL DEFAULT 1,
    created_at DATETIME(6)  NOT NULL,
    CONSTRAINT uq_photo_source_accounts_username UNIQUE (username),
    CONSTRAINT fk_photo_source_accounts_team FOREIGN KEY (team_id) REFERENCES teams (id) ON DELETE CASCADE
);

ALTER TABLE posts
    ADD COLUMN photo_account           VARCHAR(64) NULL,
    ADD COLUMN photo_page_url          VARCHAR(2000) NULL,
    ADD COLUMN photo_permission_status VARCHAR(16) NULL;
