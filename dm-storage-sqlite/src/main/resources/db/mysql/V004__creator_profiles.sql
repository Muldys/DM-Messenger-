CREATE TABLE creator_profiles (
    player_uuid VARCHAR(36) NOT NULL PRIMARY KEY,
    player_name VARCHAR(16) NOT NULL,
    custom_prefix TEXT,
    youtube_url VARCHAR(512) NOT NULL DEFAULT '',
    twitch_url VARCHAR(512) NOT NULL DEFAULT '',
    youtube_live INTEGER NOT NULL DEFAULT 0 CHECK(youtube_live IN (0,1)),
    twitch_live INTEGER NOT NULL DEFAULT 0 CHECK(twitch_live IN (0,1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE creator_link_requests (
    player_uuid VARCHAR(36) NOT NULL,
    platform VARCHAR(8) NOT NULL CHECK(platform IN ('YOUTUBE','TWITCH')),
    player_name VARCHAR(16) NOT NULL,
    url VARCHAR(512) NOT NULL,
    requested_at BIGINT NOT NULL,
    PRIMARY KEY(player_uuid,platform),
    FOREIGN KEY(player_uuid) REFERENCES creator_profiles(player_uuid) ON DELETE CASCADE,
    INDEX creator_requests_name(platform,player_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
