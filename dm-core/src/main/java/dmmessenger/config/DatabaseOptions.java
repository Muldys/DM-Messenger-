package dmmessenger.config;

public record DatabaseOptions(String file, int busyTimeoutMillis, int queueCapacity, String backend,
        String mysqlHost, int mysqlPort, String mysqlDatabase, String mysqlUsername, String mysqlPassword,
        String mysqlSslMode, int poolSize, int workerThreads, int connectionTimeoutMillis) {
    public DatabaseOptions(String file, int busyTimeoutMillis, int queueCapacity) {
        this(file, busyTimeoutMillis, queueCapacity, "sqlite", "127.0.0.1", 3306,
                "dmmessenger", "dmmessenger", "", "VERIFY_IDENTITY", 4, 4, 5000);
    }

    @Override public String toString() {
        return "DatabaseOptions[backend=" + backend + ", file=" + file + ", mysqlHost=" + mysqlHost
                + ", mysqlPort=" + mysqlPort + ", mysqlDatabase=" + mysqlDatabase
                + ", mysqlUsername=" + mysqlUsername + ", mysqlPassword=<redacted>, mysqlSslMode=" + mysqlSslMode
                + ", poolSize=" + poolSize + ", workerThreads=" + workerThreads
                + ", connectionTimeoutMillis=" + connectionTimeoutMillis
                + ", busyTimeoutMillis=" + busyTimeoutMillis + ", queueCapacity=" + queueCapacity + "]";
    }
}
