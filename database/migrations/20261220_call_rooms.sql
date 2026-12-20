-- Additive migration for existing MySQL 8 installations. Run once before deploying the server.
CREATE TABLE IF NOT EXISTS call_rooms (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    conversation_id BIGINT UNSIGNED NOT NULL,
    caller_id BIGINT UNSIGNED NOT NULL,
    client_id CHAR(36) CHARACTER SET ascii NOT NULL,
    media ENUM('AUDIO','VIDEO') NOT NULL,
    status ENUM('RINGING','CONNECTED','ENDED','MISSED','CANCELLED','REJECTED','FAILED') NOT NULL DEFAULT 'RINGING',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    connected_at DATETIME(3) NULL,
    ended_at DATETIME(3) NULL,
    live_conversation BIGINT UNSIGNED GENERATED ALWAYS AS (IF(ended_at IS NULL,conversation_id,NULL)) STORED,
    PRIMARY KEY(id),
    UNIQUE KEY uq_room_live (live_conversation),
    UNIQUE KEY uq_room_retry (caller_id,client_id),
    KEY ix_room_history (conversation_id,created_at,id),
    KEY ix_room_timeout (ended_at,created_at),
    CONSTRAINT fk_room_chat FOREIGN KEY (conversation_id) REFERENCES conversations(id),
    CONSTRAINT fk_room_creator FOREIGN KEY (caller_id) REFERENCES users(id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS call_room_members (
    room_id BIGINT UNSIGNED NOT NULL,
    user_id BIGINT UNSIGNED NOT NULL,
    state ENUM('INVITED','JOINED','DECLINED','LEFT') NOT NULL,
    session_id CHAR(36) CHARACTER SET ascii NULL,
    last_seen DATETIME(3) NULL,
    media_ready BOOLEAN NOT NULL DEFAULT FALSE,
    joined_user BIGINT UNSIGNED GENERATED ALWAYS AS (IF(state='JOINED',user_id,NULL)) STORED,
    PRIMARY KEY (room_id,user_id),
    UNIQUE KEY uq_room_user (joined_user),
    KEY ix_room_inbox (user_id,state,room_id),
    CONSTRAINT fk_room_participant FOREIGN KEY (user_id) REFERENCES users(id),
    CONSTRAINT fk_room_parent FOREIGN KEY (room_id) REFERENCES call_rooms(id) ON DELETE CASCADE
) ENGINE=InnoDB;
