package dmmessenger.config;

public record PasswordPolicy(int iterations, int queueCapacity, int maxLength) {
    public static final int MIN_ITERATIONS = 100_000;
    public static final int MAX_ITERATIONS = 2_000_000;
    public static final int MIN_QUEUE_CAPACITY = 1;
    public static final int MAX_QUEUE_CAPACITY = 128;
    public static final int MIN_LENGTH = 1;
    // The group action packet codec also enforces this hard limit.
    public static final int MAX_LENGTH = 128;

    public static final PasswordPolicy DEFAULTS = new PasswordPolicy(600_000, 8, 128);

    public PasswordPolicy {
        if (!supportsIterations(iterations)) {
            throw new IllegalArgumentException("PBKDF2 iterations must be between " + MIN_ITERATIONS + " and " + MAX_ITERATIONS);
        }
        if (queueCapacity < MIN_QUEUE_CAPACITY || queueCapacity > MAX_QUEUE_CAPACITY) {
            throw new IllegalArgumentException("Password queue capacity must be between " + MIN_QUEUE_CAPACITY + " and " + MAX_QUEUE_CAPACITY);
        }
        if (maxLength < MIN_LENGTH || maxLength > MAX_LENGTH) {
            throw new IllegalArgumentException("Maximum password length must be between " + MIN_LENGTH + " and " + MAX_LENGTH);
        }
    }

    public static boolean supportsIterations(int iterations) {
        return iterations >= MIN_ITERATIONS && iterations <= MAX_ITERATIONS;
    }
}
