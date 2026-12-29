CREATE TABLE creator_profiles (
    player_uuid TEXT PRIMARY KEY,
    player_name TEXT NOT NULL,
    custom_prefix TEXT,
    youtube_url TEXT NOT NULL DEFAULT '',
    twitch_url TEXT NOT NULL DEFAULT '',
    youtube_live INTEGER NOT NULL DEFAULT 0 CHECK(youtube_live IN (0,1)),
    twitch_live INTEGER NOT NULL DEFAULT 0 CHECK(twitch_live IN (0,1))
);
CREATE TABLE creator_link_requests (
    player_uuid TEXT NOT NULL REFERENCES creator_profiles(player_uuid) ON DELETE CASCADE,
    platform TEXT NOT NULL CHECK(platform IN ('YOUTUBE','TWITCH')),
    player_name TEXT NOT NULL,
    url TEXT NOT NULL,
    requested_at INTEGER NOT NULL,
    PRIMARY KEY(player_uuid,platform)
);
CREATE INDEX creator_requests_name ON creator_link_requests(platform,player_name);
