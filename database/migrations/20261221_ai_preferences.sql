-- Run once against the existing ChatApp database, before enabling AI.
-- A missing preference row always means no consent.
CREATE TABLE ai_user_preferences (
    user_id BIGINT UNSIGNED NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT FALSE,
    share_content BOOLEAN NOT NULL DEFAULT FALSE,
    language VARCHAR(35) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'vi',
    revision BIGINT UNSIGNED NOT NULL DEFAULT 1,
    PRIMARY KEY (user_id),
    CONSTRAINT fk_ai_pref_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT fk_ai_pref_language FOREIGN KEY (language) REFERENCES languages (code)
) ENGINE = InnoDB;
