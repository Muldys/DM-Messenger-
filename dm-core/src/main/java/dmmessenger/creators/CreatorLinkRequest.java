package dmmessenger.creators;

import java.util.UUID;

public record CreatorLinkRequest(UUID playerUuid, String playerName, CreatorPlatform platform,
                                 String url, long requestedAt) { }
