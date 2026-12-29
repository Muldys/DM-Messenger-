package dmmessenger.client;

/** Locks one voice protocol per play connection so two UDP clients never replace the same player source. */
final class VoiceTransportSelection {
    enum Protocol { DISCOVERING, PLASMO, SIMPLE }
    private volatile Protocol protocol = Protocol.DISCOVERING;
    private final long joinedAt;
    private long nextProbe;
    private int probes;
    VoiceTransportSelection(long joinedAt) { this.joinedAt = joinedAt; }
    Protocol protocol() { return protocol; }
    synchronized boolean plasmo() {
        if (protocol == Protocol.SIMPLE) return false;
        protocol = Protocol.PLASMO; return true;
    }
    synchronized boolean simple() {
        if (protocol == Protocol.PLASMO) return false;
        protocol = Protocol.SIMPLE; return true;
    }
    synchronized boolean probeSimple(long now, boolean plasmoAdvertised) {
        if (protocol != Protocol.DISCOVERING) return false;
        if (plasmoAdvertised) { protocol = Protocol.PLASMO; return false; }
        if (now - joinedAt < 1_500_000_000L || probes >= 5 || probes > 0 && now - nextProbe < 0) return false;
        probes++; nextProbe = now + 2_000_000_000L; return true;
    }
}
