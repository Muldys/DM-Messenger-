package dmmessenger.security;

import dmmessenger.config.AuthenticationOptions;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.Supplier;

/** Server-thread access grants bound to connection identity, never persisted against a UUID. */
public final class ConnectionAuthentication<P> {
    public record Change<P>(P player, boolean allowed) { }
    private final Supplier<AuthenticationOptions> options;
    private final BiPredicate<P, String> permission;
    private final Map<P, Boolean> manual = new IdentityHashMap<>();
    private final Map<P, Boolean> observed = new IdentityHashMap<>();
    private final Map<P, Boolean> effective = new IdentityHashMap<>();
    private final Map<P, Long> revisions = new IdentityHashMap<>();
    private final Map<P, Long> observedRevisions = new IdentityHashMap<>();
    private long nextRevision;
    private AuthenticationOptions previous;

    public ConnectionAuthentication(Supplier<AuthenticationOptions> options, BiPredicate<P, String> permission) {
        this.options = options;
        this.permission = permission;
        previous = options.get();
    }
    /** Repeated lifecycle notifications must preserve a provider's early auto-login confirmation. */
    public void join(P player) {
        java.util.Objects.requireNonNull(player, "player");
        if (manual.containsKey(player)) return;
        manual.put(player, false);
        observed.put(player, false);
        effective.put(player, false);
        long revision = ++nextRevision;
        revisions.put(player, revision);
        observedRevisions.put(player, revision);
    }
    public void quit(P player) {
        manual.remove(player); observed.remove(player); effective.remove(player);
        revisions.remove(player); observedRevisions.remove(player);
    }
    public boolean allowed(P player) {
        refresh();
        if (!manual.containsKey(player)) return false;
        boolean value = switch (previous.mode()) {
            case DISABLED -> true;
            case PERMISSION -> permission.test(player, previous.permission());
            case SESSION -> Boolean.TRUE.equals(manual.get(player));
        };
        if (value != Boolean.TRUE.equals(effective.get(player))) {
            effective.put(player, value);
            revisions.put(player, ++nextRevision);
        }
        return value;
    }
    /** Capture when accepting work and compare before publishing its asynchronous result. */
    public long revision(P player) {
        allowed(player);
        return revisions.getOrDefault(player, 0L);
    }
    public boolean setSession(P player, boolean allowed) {
        refresh();
        if (previous.mode() != AuthenticationOptions.Mode.SESSION || !manual.containsKey(player)) return false;
        manual.put(player, allowed);
        allowed(player);
        return true;
    }
    public List<Change<P>> changes() {
        refresh();
        var changes = new ArrayList<Change<P>>();
        for (P player : manual.keySet()) {
            boolean value = allowed(player);
            long revision = revisions.get(player);
            if (value != Boolean.TRUE.equals(observed.get(player))
                    || revision != observedRevisions.get(player)) {
                observed.put(player, value);
                observedRevisions.put(player, revision);
                changes.add(new Change<>(player, value));
            }
        }
        return changes;
    }
    private void refresh() {
        AuthenticationOptions next = options.get();
        if (!next.equals(previous)) {
            manual.replaceAll((player, grant) -> false);
            revisions.replaceAll((player, revision) -> ++nextRevision);
            previous = next;
        }
    }
    public void clear() {
        manual.clear(); observed.clear(); effective.clear(); revisions.clear(); observedRevisions.clear();
    }
}
