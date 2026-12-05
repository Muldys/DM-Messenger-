package dmmessenger.config;

public record ChannelDefinition(String id, boolean enabled, String routing,
        String readPermission, String sendPermission, String exposure, String format,
        double radius, String globalSymbol, boolean allDimensions,
        boolean notifyNoReceivers, java.util.Set<String> worlds) {
    public ChannelDefinition {
        worlds = java.util.Set.copyOf(worlds);
    }

    public ChannelDefinition(String id, boolean enabled, String routing, String readPermission,
            String sendPermission, String exposure, String format, double radius,
            String globalSymbol, boolean allDimensions) {
        this(id, enabled, routing, readPermission, sendPermission, exposure, format, radius,
                globalSymbol, allDimensions, true, java.util.Set.of());
    }

    public boolean allowsWorld(String world) { return worlds.isEmpty() || worlds.contains(world); }
    public boolean textChannel() {
        return "local".equals(id) || "global".equals(id) || "admin".equals(id)
                || java.util.Set.of("local_xz", "global", "authorized_broadcast").contains(routing);
    }
}
