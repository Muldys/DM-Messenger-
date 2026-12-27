package dmmessenger.client.ui;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Game-independent, bounded roster with stable speech-onset promotion. Times are monotonic nanos. */
final class VoiceHudRoster {
    static final int MAX_VISIBLE = 5;
    static final int MAX_TRACKED = 128;
    static final long HANGOVER = TimeUnit.MILLISECONDS.toNanos(180);
    static final long RECENT = TimeUnit.SECONDS.toNanos(2);

    record Member(UUID id, String name, boolean muted, boolean deafened) { }
    record Entry(Member member, boolean speaking) { }
    private static final class Tracked {
        Member member;
        long lastSpeech, promotion;
        boolean hasSpoken, talking;
        Tracked(Member member) { this.member = member; }
        boolean speaking(long now) { return hasSpoken && now - lastSpeech < HANGOVER; }
    }
    private final LinkedHashMap<UUID, Tracked> tracked = new LinkedHashMap<>();
    private Object connection;
    private UUID scope;
    private long serial;

    List<Entry> update(Object connection, UUID scope, List<Member> members, Set<UUID> talking, long now) {
        if (this.connection != connection || !Objects.equals(this.scope, scope)) {
            clear();
            this.connection = connection;
            this.scope = scope;
        }
        if (connection == null) return List.of();
        Set<UUID> allowed = new HashSet<>();
        for (Member member : members) {
            if (member.id() == null) continue;
            allowed.add(member.id());
        }
        tracked.entrySet().removeIf(entry -> scope != null ? !allowed.contains(entry.getKey())
                : !talking.contains(entry.getKey()) && now - entry.getValue().lastSpeech >= RECENT);
        for (Member member : members) {
            if (member.id() == null || scope == null && !talking.contains(member.id())) continue;
            Tracked item = tracked.get(member.id());
            if (item == null) {
                if (tracked.size() == MAX_TRACKED) {
                    // A new audible speaker may replace the oldest quiet proximity entry.
                    UUID oldest = tracked.entrySet().stream().filter(e -> !talking.contains(e.getKey()))
                            .min(Comparator.comparingLong(e -> e.getValue().lastSpeech))
                            .map(java.util.Map.Entry::getKey).orElse(null);
                    if (oldest == null) continue;
                    tracked.remove(oldest);
                }
                item = new Tracked(member);
                tracked.put(member.id(), item);
            }
            item.member = member;
        }
        for (var pair : tracked.entrySet()) {
            Tracked item = pair.getValue();
            boolean speaking = talking.contains(pair.getKey()) && !item.member.muted() && !item.member.deafened();
            if (speaking) {
                // Refresh duration each frame, but promote only a new utterance.
                if (!item.talking && !item.speaking(now)) item.promotion = ++serial;
                item.hasSpoken = true;
                item.lastSpeech = now;
            } else if (item.member.muted() || item.member.deafened()) item.hasSpoken = false;
            item.talking = speaking;
        }
        var ordered = new ArrayList<>(tracked.values());
        // List.sort is stable: equal-priority silent members retain snapshot insertion order.
        ordered.sort(Comparator.<Tracked, Boolean>comparing(item -> item.speaking(now)).reversed()
                .thenComparing(Comparator.comparingLong((Tracked item) -> item.promotion).reversed()));
        return ordered.stream().limit(MAX_VISIBLE).map(item -> new Entry(item.member, item.speaking(now))).toList();
    }

    void clear() { tracked.clear(); connection = null; scope = null; serial = 0; }
    int trackedCount() { return tracked.size(); }
}
