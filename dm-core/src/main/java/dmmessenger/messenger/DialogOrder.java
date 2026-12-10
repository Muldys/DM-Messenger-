package dmmessenger.messenger;

/** Fixed service channels first; all other conversations share an activity order. */
public final class DialogOrder {
    private DialogOrder() { }
    public static boolean pinned(String id) { return "general".equals(id) || "admin".equals(id); }
    public static boolean isChannelDialog(String id) {
        return pinned(id) || (id != null && id.startsWith("group:"));
    }
    private static int rank(String id) { return "general".equals(id) ? 0 : "admin".equals(id) ? 1 : 2; }
    public static int compare(String leftId, long leftTime, String rightId, long rightTime) {
        int rank = Integer.compare(rank(leftId), rank(rightId));
        if (rank != 0) return rank;
        int time = Long.compare(rightTime, leftTime);
        return time != 0 ? time : leftId.compareTo(rightId);
    }
}
