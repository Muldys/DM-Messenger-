package dmmessenger.config;

public record DatabaseOptions(String file, int busyTimeoutMillis, int queueCapacity) { }
