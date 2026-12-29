package dmmessenger.creators;

public final class CreatorException extends IllegalArgumentException {
    public enum Code {
        INVALID_URL, INVALID_PREFIX, INVALID_PLAYER, NO_PENDING_REQUEST, AMBIGUOUS_REQUEST, NO_APPROVED_CHANNEL
    }
    private final Code code;
    public CreatorException(Code code) { super(code.name()); this.code = code; }
    public Code code() { return code; }
}
