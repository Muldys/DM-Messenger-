package dmmessenger.chat;

import java.util.UUID;

/** Immutable position and session identity; never retains a platform player. */
public record PlayerSnapshot(UUID uuid, String name, String world, double x, double z, int sessionId) { }
