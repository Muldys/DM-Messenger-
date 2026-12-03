package dmmessenger.paper;

import dmmessenger.chat.PlayerSnapshot;
import dmmessenger.messenger.MessengerRepository;
import dmmessenger.messenger.VoiceMessageCodec;
import dmmessenger.messenger.VoiceRoutingPolicy;
import dmmessenger.messenger.VoiceStorage;
import dmmessenger.protocol.Messages;
import dmmessenger.security.InFlightGate;
import dmmessenger.security.InputRules;
import dmmessenger.security.RequestGuard;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** File work stays on the bounded worker; live access checks stay on Paper's main thread. */
final class PaperVoice {
    private final PaperRuntime runtime;
    private final Map<Path, VoiceStorage> storages = new java.util.concurrent.ConcurrentHashMap<>();
    private final InFlightGate downloads = new InFlightGate();
    PaperVoice(PaperRuntime runtime) { this.runtime = runtime; }

    private VoiceStorage storage(String relative) {
        Path root = runtime.directory.resolve(relative).normalize();
        VoiceStorage storage = storages.computeIfAbsent(root, unused -> new VoiceStorage(runtime.directory, relative));
        storage.configureMaxBytes(runtime.config().security().limits().maxVoiceBytes());
        return storage;
    }

    void upload(Player sender, Messages.VoiceSend upload) {
        var options = runtime.config().messenger();
        if (!runtime.current(sender) || !runtime.hasClient(sender.getUniqueId()) || !options.enabled() || !options.voiceEnabled()
                || !InputRules.text(upload.targetUuid(), InputRules.MAX_TARGET, false) || upload.audioData() == null
                || upload.audioData().length > runtime.config().security().limits().maxVoiceBytes()
                || upload.durationMs() <= 0 || upload.durationMs() > options.maxVoiceSeconds() * 1000
                || !runtime.guard().allow(sender.getUniqueId(), RequestGuard.Action.VOICE_UPLOAD)
                || !runtime.guard().reserveVoice(sender.getUniqueId(), options.voiceCooldownSeconds()) || runtime.muted(sender)) return;
        // UPLOAD_BYTES is charged by transport before fragment allocation.
        runtime.file(() -> VoiceMessageCodec.isValid(upload.audioData(), options.maxVoiceSeconds() * 1000)
                        && VoiceMessageCodec.durationMs(upload.audioData()) == upload.durationMs())
                .whenComplete((valid, error) -> runtime.execute(() -> {
                    if (!runtime.current(sender) || runtime.muted(sender) || error != null || !Boolean.TRUE.equals(valid)) return;
                    if (VoiceRoutingPolicy.isChannelTarget(upload.targetUuid())) route(sender, upload.targetUuid(), selected -> {
                        if (selected == null || selected.denial() != null) { denied(sender, selected); return; }
                        persistChannel(sender, upload, selected);
                    });
                    else {
                        UUID peer = PaperMessenger.uuid(upload.targetUuid());
                        if (peer == null) return;
                        String name = sender.getName();
                        runtime.privateMessages.sendVoice(sender.getUniqueId(), peer, peer.toString(), target ->
                                saveVoice(sender, upload).thenCompose(id -> runtime.messenger.saveMessage(sender.getUniqueId(), name,
                                        target.uuid(), target.name(), "Voice message", id, upload.durationMs(), false)));
                    }
                }));
    }

    private void denied(Player sender, VoiceRoutingPolicy.Route route) {
        String key = route != null && route.denial() == VoiceRoutingPolicy.Denial.GROUP_DISABLED
                ? "dmmessenger.voice.disabled_group" : "dmmessenger.voice.disabled_chat";
        sender.sendMessage(Component.translatable(key).fallback("[DM] Голосовые сообщения в этом чате отключены."));
    }

    private List<PlayerSnapshot> players() { return Bukkit.getOnlinePlayers().stream().map(runtime::snapshot).toList(); }
    private boolean allowed(UUID id, String node) { Player player = Bukkit.getPlayer(id); return runtime.current(player) && runtime.allowed(player, node); }
    private void route(Player sender, String target, Consumer<VoiceRoutingPolicy.Route> result) {
        if (!runtime.current(sender) || runtime.muted(sender)) { result.accept(null); return; }
        if (target.startsWith("group:")) {
            long id;
            try { id = Long.parseLong(target.substring(6)); } catch (NumberFormatException invalid) { result.accept(null); return; }
            runtime.groups().getGroupDetails(id).whenComplete((details, error) -> runtime.execute(() -> {
                if (!runtime.current(sender) || runtime.muted(sender) || error != null || details == null) { result.accept(null); return; }
                result.accept(VoiceRoutingPolicy.group(runtime.config(), details, runtime.snapshot(sender), players(), runtime::hasClient));
            }));
        } else result.accept(VoiceRoutingPolicy.channel(runtime.config(), target, runtime.globalDefault(sender.getUniqueId()),
                runtime.snapshot(sender), players(), runtime::hasClient, this::allowed));
    }

    private CompletableFuture<Long> saveVoice(Player sender, Messages.VoiceSend upload) {
        var options = runtime.config().messenger();
        UUID id = sender.getUniqueId();
        return runtime.file(() -> {
            try { return storage(options.voiceStorageDir()).save(id, upload.audioData(), options.maxVoiceStorageMb()); }
            catch (Exception error) { throw new java.util.concurrent.CompletionException(error); }
        }).thenCompose(file -> runtime.messenger.saveVoiceNote(id, file, upload.durationMs(), upload.audioData().length));
    }

    private void persistChannel(Player sender, Messages.VoiceSend upload, VoiceRoutingPolicy.Route initial) {
        UUID senderId = sender.getUniqueId();
        String senderName = sender.getName();
        saveVoice(sender, upload).whenComplete((voiceId, error) -> runtime.execute(() -> {
            if (!runtime.current(sender) || runtime.muted(sender)) return;
            if (error != null) { runtime.logFailure("Cannot save voice", error); return; }
            route(sender, upload.targetUuid(), beforeSave -> {
                if (beforeSave == null || beforeSave.denial() != null) return;
                List<UUID> viewers = initial.recipients().stream().map(PlayerSnapshot::uuid).toList();
                runtime.messenger.saveChannelMessage(initial.channelType(), initial.channelKey(), initial.subType(), senderId, senderName,
                        "Voice message", voiceId, upload.durationMs(), viewers).whenComplete((saved, saveError) -> runtime.execute(() -> {
                    if (!runtime.current(sender) || runtime.muted(sender) || saveError != null) return;
                    route(sender, upload.targetUuid(), current -> {
                        if (current == null || current.denial() != null) return;
                        Map<UUID, Integer> original = new HashMap<>();
                        initial.recipients().forEach(recipient -> original.put(recipient.uuid(), recipient.sessionId()));
                        String duration = String.format(java.util.Locale.ROOT, "%d:%02d", upload.durationMs() / 60000, upload.durationMs() / 1000 % 60);
                        Component button = Component.translatable("dmmessenger.voice.play", Component.text(duration))
                                .fallback("[▶ Голосовое %s]").color(TextColor.color(0x75B7FF))
                                .clickEvent(ClickEvent.suggestCommand("__dm_voice:" + voiceId));
                        var definition = runtime.config().channels().get(initial.subType());
                        String template = definition == null ? "{player}: {message}" : definition.format();
                        Component line = runtime.format(sender, initial.subType(), template, "", null, button);
                        boolean listener = false;
                        for (var recipient : current.recipients()) {
                            if (!Integer.valueOf(recipient.sessionId()).equals(original.get(recipient.uuid()))) continue;
                            Player player = Bukkit.getPlayer(recipient.uuid());
                            if (!runtime.current(player)) continue;
                            if (!recipient.uuid().equals(senderId)) listener = true;
                            runtime.deliver(player, initial.dialogId(), line);
                            runtime.send(recipient.uuid(), new Messages.MessengerEvent(initial.dialogId(), PaperMessenger.title(initial.dialogId()), "", true,
                                    new Messages.MessageEntry(saved.id(), recipient.uuid().equals(senderId), "Voice message", voiceId, upload.durationMs(), saved.createdAt(), true)));
                        }
                        if (initial.subType().equals("local") && !listener) runtime.notice(sender, runtime.config().message("local.no_receivers"));
                    });
                }));
            });
        }));
    }

    void download(Player player, long id) {
        if (!runtime.current(player) || !runtime.hasClient(player.getUniqueId()) || !runtime.config().messenger().enabled()
                || !runtime.config().messenger().voiceEnabled() || id <= 0
                || !runtime.guard().allow(player.getUniqueId(), RequestGuard.Action.VOICE_DOWNLOAD)) return;
        var security = runtime.config().security();
        var lease = downloads.acquire(player.getUniqueId(), id, security.concurrentDownloads(), security.globalConcurrentDownloads());
        if (lease == null) return;
        String directory = runtime.config().messenger().voiceStorageDir();
        runtime.messenger.getAuthorizedVoiceNote(id, player.getUniqueId()).whenComplete((meta, error) -> {
            if (!runtime.active()) { lease.close(); return; }
            runtime.execute(() -> {
                if (!runtime.current(player) || error != null || meta == null || !canRead(player, meta)) { lease.close(); return; }
                runtime.file(() -> {
                    try { return storage(directory).load(meta.fileName()); }
                    catch (Exception failure) { throw new java.util.concurrent.CompletionException(failure); }
                }).thenCompose(bytes -> runtime.messenger.getAuthorizedVoiceNote(id, player.getUniqueId())
                        .thenApply(current -> new Download(bytes, current)))
                        .whenComplete((download, failure) -> {
                            if (!runtime.active()) { lease.close(); return; }
                            runtime.execute(() -> {
                                try {
                                    if (!runtime.current(player) || failure != null || download.meta() == null || !canRead(player, download.meta())
                                            || !runtime.hasClient(player.getUniqueId()) || download.bytes().length > runtime.config().security().limits().maxVoiceBytes()
                                            || !runtime.guard().allow(player.getUniqueId(), RequestGuard.Action.DOWNLOAD_BYTES, download.bytes().length)) return;
                                    runtime.send(player.getUniqueId(), new Messages.VoiceData(id, download.meta().durationMs(), download.bytes()));
                                } finally { lease.close(); }
                            });
                        });
            });
        });
    }
    private boolean canRead(Player player, MessengerRepository.VoiceMeta meta) {
        return VoiceRoutingPolicy.canRead(runtime.config(), meta.channelType(), player.getUniqueId(), this::allowed);
    }
    private record Download(byte[] bytes, MessengerRepository.VoiceMeta meta) { }
}
