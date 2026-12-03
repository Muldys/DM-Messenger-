package dmmessenger.config;

public record ChannelDefinition(String id, boolean enabled, String routing,
        String readPermission, String sendPermission, String exposure, String format,
        double radius, String globalSymbol, boolean allDimensions) { }
