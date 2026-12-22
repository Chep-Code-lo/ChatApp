CREATE TABLE IF NOT EXISTS ai_daily_usage (
    usage_day DATE NOT NULL,
    account_id BIGINT UNSIGNED NOT NULL COMMENT '0 = global, otherwise users.id',
    requests INT UNSIGNED NOT NULL DEFAULT 0,
    minute_no INT UNSIGNED NOT NULL DEFAULT 0,
    minute_requests INT UNSIGNED NOT NULL DEFAULT 0,
    tokens BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (usage_day, account_id),
    CONSTRAINT ck_ai_usage_tokens CHECK (tokens >= 0)
) ENGINE = InnoDB;
